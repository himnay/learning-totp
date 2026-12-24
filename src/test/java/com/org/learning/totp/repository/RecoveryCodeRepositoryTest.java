package com.org.learning.totp.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.dao.DuplicateKeyException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(
        classes = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            TransactionAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class,
            FlywayAutoConfiguration.class,
            TotpSeedRepository.class,
            RecoveryCodeRepository.class
        })
class RecoveryCodeRepositoryTest {

    private static final String APP_ID = "app-recovery";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private TotpSeedRepository seedRepository;

    @Autowired
    private RecoveryCodeRepository repository;

    @BeforeEach
    void registerApp() {
        seedRepository.upsert(APP_ID, "learning-totp", "JBSWY3DPEHPK3PXP");
    }

    @Test
    @DisplayName("replaceAll() keeps the old batch when the new one cannot be stored")
    void aFailedReplacementLeavesTheOldBatchUsable() {
        repository.replaceAll(APP_ID, List.of("old-code"));

        assertThatThrownBy(() -> repository.replaceAll(APP_ID, List.of("twice", "twice")))
                .isInstanceOf(DuplicateKeyException.class);

        assertThat(repository.redeem(APP_ID, "old-code")).isTrue();
    }

    @Test
    @DisplayName("concurrent replaceAll() calls leave exactly one batch valid")
    void concurrentReplacementsLeaveOneBatch() throws Exception {
        int callers = 4;
        for (int round = 0; round < 10; round++) {
            List<String> codes = IntStream.range(0, callers).mapToObj(caller -> "code-" + caller).toList();
            var start = new CyclicBarrier(callers);

            try (var executor = Executors.newFixedThreadPool(callers)) {
                var calls = codes.stream()
                        .map(code -> executor.submit(() -> {
                            start.await();
                            repository.replaceAll(APP_ID, List.of(code));
                            return null;
                        }))
                        .toList();
                for (var call : calls) {
                    call.get();
                }
            }

            assertThat(codes).filteredOn(code -> repository.redeem(APP_ID, code)).hasSize(1);
        }
    }
}
