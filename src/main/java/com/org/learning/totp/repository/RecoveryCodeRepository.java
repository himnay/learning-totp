package com.org.learning.totp.repository;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Plain {@link JdbcTemplate} persistence for {@code totp_recovery_code}. Codes are stored as-is
 * (not hashed) — see the README for what a production deployment would add here.
 */
@Repository
@RequiredArgsConstructor
public class RecoveryCodeRepository {

    private final JdbcTemplate jdbc;

    /**
     * Swaps the codes issued for this app for a fresh batch, all or nothing. Locking the app's seed
     * row makes concurrent calls for one app take turns: otherwise neither would see (and delete)
     * the rows the other is inserting, and both batches would stay valid.
     */
    @Transactional
    public void replaceAll(String appId, List<String> codes) {
        jdbc.queryForList("SELECT id FROM totp_seed WHERE app_id = ? FOR UPDATE", appId);
        jdbc.update("DELETE FROM totp_recovery_code WHERE app_id = ?", appId);

        List<Object[]> batchArgs = codes.stream().map(code -> new Object[] {appId, code}).toList();
        jdbc.batchUpdate("INSERT INTO totp_recovery_code (app_id, code) VALUES (?, ?)", batchArgs);
    }

    /**
     * Atomically redeems a code: flips {@code used} only if a matching, still-unused row exists.
     * Returns {@code true} exactly once per valid code — a second attempt with the same code (or
     * one that never existed) affects zero rows and returns {@code false}. Deliberately doesn't
     * distinguish "wrong code" from "already used" from "unknown app" in its return value —
     * leaking that distinction would help an attacker enumerate valid codes.
     */
    public boolean redeem(String appId, String code) {
        int updated =
                jdbc.update(
                        """
                        UPDATE totp_recovery_code SET used = TRUE, used_at = NOW()
                        WHERE app_id = ? AND code = ? AND used = FALSE
                        """,
                        appId,
                        code);
        return updated == 1;
    }
}
