# learning-totp

<img src="image/spring-logo.png" alt="Spring" width="70"/>

Six REST APIs — **register** an app, **generate-qr**/**generate** a TOTP code two ways,
**validate-qr**/**validate** it, and **generate**/**validate** one-time recovery codes — built
entirely on beans that
[`totp-spring-boot-starter`](https://github.com/samdjstevens/java-totp/blob/master/totp-spring-boot-starter/README.md)
auto-configures for [`dev.samstevens.totp`](https://github.com/samdjstevens/java-totp), with the
secret and recovery codes persisted in Postgres via Flyway-managed migrations.

This is deliberately narrower in scope than its sibling
[`learning-utility`](https://github.com/himnay/learning-utility), which wires the plain `dev.samstevens.totp:totp`
library **by hand** (`new DefaultSecretGenerator()`, `new DefaultCodeVerifier(...)`, etc.) and
additionally encrypts the secret at rest. This project injects every TOTP collaborator
([`SecretGenerator`][SecretGenerator], [`QrDataFactory`][QrDataFactory], [`QrGenerator`][QrGenerator], [`CodeGenerator`][CodeGenerator], [`CodeVerifier`][CodeVerifier],
[`RecoveryCodeGenerator`][RecoveryCodeGenerator]) as a Spring bean the starter builds for you from `application.yaml`
properties — no manual `new Default...()` wiring. The trade-off, and a genuine gotcha this README
documents in detail, is that the starter needed one line of help to even auto-configure on a
modern Spring Boot version — see
[§4](#4-the-gotcha-the-starter-doesnt-auto-configure-out-of-the-box).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. 🧰 [Tech stack](#1-tech-stack)
2. 🏗️ [Architecture](#2-architecture)
3. 🚀 [How the starter auto-configures TOTP](#3-how-the-starter-auto-configures-totp)
4. ⚠️ [The gotcha: the starter doesn't auto-configure out of the box](#4-the-gotcha-the-starter-doesnt-auto-configure-out-of-the-box)
5. 💡 [How TOTP actually works](#5-how-totp-actually-works)
6. 🔐 [Why registration is a separate step](#6-why-registration-is-a-separate-step)
7. 🔑 [Recovery codes](#7-recovery-codes)
8. 🔹 [Sequence diagrams](#8-sequence-diagrams)
9. 📚 [API reference](#9-api-reference)
10. 🗄️ [Data model](#10-data-model)
11. ⚙️ [Configuration reference](#11-configuration-reference)
12. 🤖 [Project structure](#12-project-structure)
13. ⚠️ [Error handling](#13-error-handling)
14. 🚀 [Running](#14-running)
15. 🧪 [Testing](#15-testing)

---

<a id="1-tech-stack"></a>
## 1. 🧰 <a name="h-01-tech-stack"><img src="images/icons/heading/README/01-tech-stack.svg" height="36" align="middle" alt="Tech stack"></a>

| Concern      | Technology                                                                          |
|--------------|--------------------------------------------------------------------------------------|
| Language     | Java 27                                                                               |
| Framework    | Spring Boot 4.1.2, Spring MVC                                                        |
| TOTP         | `dev.samstevens.totp:totp-spring-boot-starter` 1.7.1 (auto-configures the core `totp` library) |
| QR rendering | ZXing (pulled in transitively by `totp`, used internally by its [`ZxingPngQrGenerator`][ZxingPngQrGenerator]) |
| Persistence  | Spring JDBC ([`JdbcTemplate`][JdbcTemplate]) + PostgreSQL + Flyway                                    |
| API docs     | springdoc-openapi (Swagger UI)                                                       |
| Testing      | JUnit 5, Testcontainers (real Postgres, no mocks)                                    |
| Build        | Maven — parent `com.org.llm:super-pom`; dependency versions from `com.org.learning:learning-bom` (no version is hardcoded in this module's `pom.xml`) |

---

<a id="2-architecture"></a>
## 2. 🏗️ <a name="h-02-architecture"><img src="images/icons/heading/README/02-architecture.svg" height="36" align="middle" alt="Architecture"></a>

```mermaid
graph TB
    subgraph "totp-spring-boot-starter (dev.samstevens.totp.spring.autoconfigure)"
        TAC[TotpAutoConfiguration]
        TP["TotpProperties<br/>@ConfigurationProperties(prefix = 'totp')"]
        TAC -->|binds| TP
        TAC -->|"@Bean"| SG[SecretGenerator]
        TAC -->|"@Bean"| QDF[QrDataFactory]
        TAC -->|"@Bean"| QG["QrGenerator<br/>(ZxingPngQrGenerator)"]
        TAC -->|"@Bean"| CG[CodeGenerator]
        TAC -->|"@Bean"| CV[CodeVerifier]
        TAC -->|"@Bean"| RCG[RecoveryCodeGenerator]
    end

    CFG["TotpStarterConfig<br/>@Import(TotpAutoConfiguration.class)<br/>— see §4"] -.enables.-> TAC

    subgraph "com.org.learning.totp"
        C[TotpController<br/>/api/v1/totp/**]
        S[TotpService]
        RS[RecoveryCodeService]
        SR[TotpSeedRepository]
        RR[RecoveryCodeRepository]
        C --> S
        C --> RS
        S -->|"register(): secretGenerator.generate()"| SG
        S -.-> QDF
        S -.-> QG
        S -->|"generate(): codeGenerator.generate"| CG
        S -->|"validate(): codeVerifier.isValidCode"| CV
        S --> SR
        RS -->|recoveryCodeGenerator.generateCodes| RCG
        RS --> RR
        RS -.needs existing seed.-> SR
    end

    SR --> DB[(Postgres<br/>totp_seed)]
    RR --> DB2[(Postgres<br/>totp_recovery_code)]

    GEH[GlobalExceptionHandler] -. exceptions .-> C
```

`TotpService`/`RecoveryCodeService` never call `new DefaultSecretGenerator()` or any other
`Default*` class — every TOTP collaborator arrives via constructor injection, sourced entirely
from the starter's auto-configuration. Persistence (`TotpSeedRepository`/`RecoveryCodeRepository`)
is plain hand-written [`JdbcTemplate`][JdbcTemplate], unrelated to the starter.

Enrollment and code retrieval are split into distinct endpoints so each collaborator bean is
exercised on its own: `register` only touches [`SecretGenerator`][SecretGenerator], `generate-qr` only touches
[`QrDataFactory`][QrDataFactory]/[`QrGenerator`][QrGenerator], and `generate` only touches [`CodeGenerator`][CodeGenerator] — all three read the
same persisted secret rather than each minting their own.

---

<a id="3-how-the-starter-auto-configures-totp"></a>
## 3. 🚀 <a name="h-03-how-the-starter-auto-configures-totp"><img src="images/icons/heading/README/03-how-the-starter-auto-configures-totp.svg" height="36" align="middle" alt="How the starter auto-configures TOTP"></a>

[`TotpAutoConfiguration`](https://github.com/samdjstevens/java-totp/blob/master/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpAutoConfiguration.java)
is an ordinary [`@Configuration`][Configuration] class, gated by [`@ConditionalOnClass(TotpInfo.class)`][ConditionalOnClass] (i.e. it
only activates when the core `totp` jar — a transitive dependency of the starter — is on the
classpath) and bound to [`@ConfigurationProperties(prefix = "totp")`][ConfigurationProperties]
([`TotpProperties`](https://github.com/samdjstevens/java-totp/blob/master/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpProperties.java)).
It declares eight [`@Bean`][Bean] methods, every one [`@ConditionalOnMissingBean`][ConditionalOnMissingBean] so any bean you define
yourself silently overrides it:

| Bean               | Default implementation                          | Reads from [`TotpProperties`][TotpProperties]                  |
|--------------------|--------------------------------------------------|------------------------------------------------|
| [`SecretGenerator`][SecretGenerator]  | `new DefaultSecretGenerator(secretLength)`        | `totp.secret.length` (default `32`)             |
| [`HashingAlgorithm`][HashingAlgorithm]  | `HashingAlgorithm.SHA1`                          | — (override by defining your own bean)          |
| [`QrDataFactory`][QrDataFactory]     | `new QrDataFactory(hashingAlgorithm, codeLength, timePeriod)` | `totp.code.length`, `totp.time.period` |
| [`QrGenerator`][QrGenerator]       | `new ZxingPngQrGenerator()`                      | —                                                |
| [`CodeGenerator`][CodeGenerator]     | `new DefaultCodeGenerator(algorithm, codeLength)` | `totp.code.length` (default `6`)                |
| [`CodeVerifier`][CodeVerifier]      | `new DefaultCodeVerifier(codeGenerator, timeProvider)`, `setTimePeriod`/`setAllowedTimePeriodDiscrepancy` applied | `totp.time.period` (default `30`, also `30` here — see the note in §5), `totp.time.discrepancy` (default `1`) |
| [`TimeProvider`][TimeProvider]      | `new SystemTimeProvider()`                       | —                                                |
| [`RecoveryCodeGenerator`][RecoveryCodeGenerator] | `new RecoveryCodeGenerator()`                | — (used by [§7](#7-recovery-codes))              |

`TotpService` injects `SecretGenerator`, `QrDataFactory`, `QrGenerator`, `CodeGenerator`,
`CodeVerifier` and `TimeProvider`; `RecoveryCodeService` injects `RecoveryCodeGenerator`. Every value in
[§11](#11-configuration-reference) is a `totp.*` property that `TotpProperties` binds and hands to
these bean factory methods — change `totp.code.length: 8` in `application.yaml` and `QrDataFactory`,
`CodeGenerator` and `CodeVerifier` all pick up 8-digit codes automatically, with no code change.
Likewise `totp.time.period` drives both `CodeVerifier`'s acceptance window and the counter this
project's `TotpService.generateOtp()` computes by hand (`time / timePeriod`) — see
[§9](#9-api-reference).

---

<a id="4-the-gotcha-the-starter-doesnt-auto-configure-out-of-the-box"></a>
## 4. ⚠️ <a name="h-04-the-gotcha-the-starter-doesn-t-auto-configure-out-of-the-box"><img src="images/icons/heading/README/04-the-gotcha-the-starter-doesn-t-auto-configure-out-of-the-box.svg" height="36" align="middle" alt="The gotcha: the starter doesn&#x27;t auto-configure out of the box"></a>

`totp-spring-boot-starter` 1.7.1 — the latest version on Maven Central, last published
2020-11-05 — registers [`TotpAutoConfiguration`][TotpAutoConfiguration] **exclusively** via the legacy
`META-INF/spring.factories` mechanism:

```
org.springframework.boot.autoconfigure.EnableAutoConfiguration=\
dev.samstevens.totp.spring.autoconfigure.TotpAutoConfiguration
```

Spring Boot 3.0 dropped support for auto-configuration entries in `spring.factories` — since then,
only `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` is
scanned. The starter jar has no such file. The practical effect on Spring Boot 4.1 (this
project's version, same story on any Boot 3+ version): **add the starter dependency alone, and
none of its beans exist.** [`SecretGenerator`][SecretGenerator], [`CodeVerifier`][CodeVerifier] and friends are simply absent from
the context — `TotpService`'s constructor injection fails at startup with
[`NoSuchBeanDefinitionException`][NoSuchBeanDefinitionException], which is exactly what happened building this repo before the fix
below was added (verified directly — `mvn verify` failed with that exact exception until this
class existed).

The fix, [`TotpStarterConfig`](src/main/java/com/org/learning/totp/config/TotpStarterConfig.java),
is three lines:

```java
@Configuration
@Import(TotpAutoConfiguration.class)
public class TotpStarterConfig {}
```

`TotpAutoConfiguration` is a perfectly normal [`@Configuration`][Configuration] class once you're inside the jar —
the only thing missing is the metadata file that would make Spring Boot import it *automatically*.
[`@Import`][Import] registers it explicitly, which also re-triggers its
[`@EnableConfigurationProperties(TotpProperties.class)`][EnableConfigurationProperties], so `totp.*` properties bind exactly as
they would if auto-configuration had picked the class up on its own. No forking or shading of the
starter jar required — this is a three-line workaround, not a maintenance burden.

**This is not a criticism of this project's approach — it's the actual state of the upstream
library.** If you use `totp-spring-boot-starter` with Spring Boot 3 or newer, you need this same
`@Import`, or an equivalent `spring.factories`-to-[`AutoConfiguration.imports`][AutoConfiguration] shim in your own
`META-INF`. It's also *why* `learning-utility` doesn't use the starter at all and wires the plain
`totp` core library by hand instead — both are valid ways to use this library on a modern Spring
Boot version; this repo exists specifically to show the starter path (and its one caveat) working.

---

<a id="5-how-totp-actually-works"></a>
## 5. 💡 <a name="h-05-how-totp-actually-works"><img src="images/icons/heading/README/05-how-totp-actually-works.svg" height="36" align="middle" alt="How TOTP actually works"></a>

TOTP ([RFC 6238](https://datatracker.ietf.org/doc/html/rfc6238)) is the algorithm behind the
6-digit codes in Google Authenticator, Authy, and similar apps. It's HOTP
([RFC 4226](https://datatracker.ietf.org/doc/html/rfc4226)) with the counter replaced by time:

```mermaid
flowchart LR
    A["Shared secret<br/>(Base32, random)"] --> D
    B["Current Unix time"] --> C["counter = floor(time / period)<br/>period = 30s (totp.time.period)"]
    C --> D["HMAC-SHA1(secret, counter)<br/>20-byte digest"]
    D --> E["Dynamic truncation<br/>(RFC 4226 §5.3)"]
    E --> F["value mod 10^digits"]
    F --> G["Zero-padded code<br/>e.g. 123456 (totp.code.length)"]
```

1. **Shared secret** — `secretGenerator.generate()` produces a random Base32 string (32 characters
   by default, `totp.secret.length`). Base32 is what the `otpauth://` URI format expects, and it's
   human-typeable if QR scanning isn't available.
2. **Time step** — instead of an incrementing counter, the counter is derived from wall-clock time
   (`floor(unix_time / period)`), so server and phone independently compute the same value with no
   round trip. This project uses the standard `totp.time.period: 30`. It used to be 60, which the
   `otpauth://` URI does advertise (`period=60`) — but **Google Authenticator ignores `period` and
   always uses 30 s**, so a phone enrolled from the QR code produced codes the server rejected.
   Keep 30 unless every client you support honours the parameter — see [§11](#11-configuration-reference).
3. **HMAC-SHA1** — the 8-byte counter is HMAC'd with the secret. SHA1 remains the de facto
   interoperability standard for TOTP (used purely as a keyed PRF here, not for collision
   resistance) — nearly every authenticator app assumes it by default.
4. **Dynamic truncation + modulo** — the 20-byte digest is truncated to 4 bytes per RFC 4226 §5.3,
   then reduced `mod 10^digits` and zero-padded to the configured code length.

**Clock drift tolerance:** `codeVerifier.isValidCode(secret, code)` doesn't just check the current
time step — it also checks `totp.time.discrepancy` steps before/after (default `1`), so a code is
accepted for roughly the surrounding ±30 seconds on top of its own 30-second window. Too narrow and
minor clock skew rejects legitimate users; too wide and you extend an attacker's replay window if a
code is intercepted.

**Single use (RFC 6238 §5.2):** after `isValidCode` says yes, `TotpService` works out which time step
matched and records it in `totp_seed.last_used_step` with one conditional `UPDATE … WHERE
last_used_step < :step` (`TotpSeedRepository.markStepUsed`, Flyway `V4`). The same code — or any
older one — is then rejected, so an intercepted code can't be replayed inside its window, and two
concurrent submissions of one code can't both succeed. Re-registering (rotating the secret) resets it.

---

<a id="6-why-registration-is-a-separate-step"></a>
## 6. 🔐 <a name="h-06-why-registration-is-a-separate-step"><img src="images/icons/heading/README/06-why-registration-is-a-separate-step.svg" height="36" align="middle" alt="Why registration is a separate step"></a>

An earlier version of this project generated a secret and rendered its QR code in the same call
that enrolled the device. That's fine for demonstrating the starter's beans in isolation, but it
conflates three independent concerns — minting a secret, showing it as a QR code, and reading the
current numeric code — that a real client needs to call separately (enroll once, then repeatedly
ask "what's the code right now?"). This project now splits them:

- **Registration** (`POST /register`) persists the secret against `appId` — `upsert()` is an
  `INSERT ... ON CONFLICT (app_id) DO UPDATE`, so calling `/register` again for an app id that
  already has a seed **rotates the secret**, invalidating whatever was scanned into an
  authenticator app before. This mirrors real "reset my 2FA for this app" flows, which are also
  destructive by nature.
- **`appId`, not `deviceId`** — a physical device can host more than one install (or version) of
  an MFA app, each needing its own secret, so the enrollment key names the *app install*, not the
  device it happens to run on. `totp_seed`/`totp_recovery_code` are keyed by `app_id` (see
  [§10](#10-data-model), migrated from `device_id` by `V3__rename_device_id_to_app_id.sql`).
- **`/generate-qr` and `/generate-code`** both require an existing registration — they look the secret
  up (`TotpSeedRepository.findByAppId`) rather than minting a new one, and throw
  `AppNotFoundException` (→ 404) if `/register` was never called for that `appId`.
- **Validation** (`POST /validate-code` and `POST /validate-qr` — identical logic, kept as two routes
  since which enrollment path a client used doesn't change how a code is checked) takes only
  `appId` and `code` — the secret never travels in the request at all — and accepts each code
  once: a replayed code returns `valid: false`.

**What this still doesn't do**, to be explicit about scope: the secret column is stored as-is, not
encrypted at rest (unlike `learning-utility`'s `TotpSecretCipher`, AES-256-GCM), and there's no
authentication gate on any endpoint — anyone who knows an `appId` can validate against it or
trigger a rotation. Nor are the validate endpoints rate-limited, although RFC 4226 §7.3 asks for
throttling: a 6-digit code falls to brute force without it (`learning-utility`'s
`TotpVerifyRateLimiter` shows one way). Both are real gaps for a production deployment; they're out of scope here
because the focus of this repo is the starter's auto-configuration and the persistence model, not
re-implementing `learning-utility`'s security hardening a second time.

---

<a id="7-recovery-codes"></a>
## 7. 🔑 <a name="h-07-recovery-codes"><img src="images/icons/heading/README/07-recovery-codes.svg" height="36" align="middle" alt="Recovery codes"></a>

The starter also auto-configures a [`RecoveryCodeGenerator`][RecoveryCodeGenerator] bean
([§3](#3-how-the-starter-auto-configures-totp)) — a fallback path into an account when the user's
device (and its TOTP app) is unavailable. `RecoveryCodeService` wires it up:

```java
String[] codes = recoveryCodeGenerator.generateCodes(count); // e.g. "tf8i-exmo-3lcb-slkm"
```

Each code is 16 characters — digits and lowercase Latin letters, dash-grouped for readability — for
roughly 82 bits of entropy per the library's own documentation. Two rules this project enforces
around them:

- **Requires an existing registration.** `POST /recovery-codes/generate` throws
  `AppNotFoundException` (→ 404) unless `/register` has already been called for that `appId` —
  recovery codes are a fallback *for* an enrolled TOTP secret, not a standalone credential.
- **Regenerating replaces the batch.** `RecoveryCodeRepository.replaceAll()` deletes every code
  previously issued for the app before inserting the new batch (in a single method, not two
  separate calls a client could interleave with a redeem) — old codes stop working the moment new
  ones are issued, same rotation semantics as the TOTP secret itself.
- **Each code works exactly once.** `POST /recovery-codes/validate` calls
  `RecoveryCodeRepository.redeem()`, which is one atomic SQL statement:

  ```sql
  UPDATE totp_recovery_code SET used = TRUE, used_at = NOW()
  WHERE app_id = ? AND code = ? AND used = FALSE
  ```

  The row only flips if it exists **and** is still unused, and the returned row-count (0 or 1) is
  the whole result — no separate read-then-write, so two concurrent redemption attempts with the
  same code can't both succeed. A wrong code, an already-used code, and an unknown app all
  return `{"valid": false}` with the same 200 response, deliberately — distinguishing them in the
  response would let an attacker probe which codes are real.

Like the TOTP secret, codes are stored as plain text in `totp_recovery_code`, not hashed — see the
scope note at the end of [§6](#6-why-registration-is-a-separate-step); the same trade-off applies
here.

---

<a id="8-sequence-diagrams"></a>
## 8. 🔹 <a name="h-08-sequence-diagrams"><img src="images/icons/heading/README/08-sequence-diagrams.svg" height="36" align="middle" alt="Sequence diagrams"></a>

### <span style="color:hsl(20,80%,58%)">Registration — generate and persist a secret</span>

```mermaid
sequenceDiagram
    actor User
    participant API as TotpController
    participant Svc as TotpService
    participant SG as SecretGenerator
    participant Repo as TotpSeedRepository
    participant DB as Postgres (totp_seed)

    User->>API: POST /api/v1/totp/register {appId, issuer?}
    API->>Svc: register(appId, issuer)
    Svc->>SG: secretGenerator.generate()
    SG-->>Svc: Base32 secret
    Svc->>Repo: upsert(appId, issuer, secret)
    Repo->>DB: INSERT ... ON CONFLICT (app_id) DO UPDATE
    DB-->>Repo: ok
    Svc-->>API: {appId, issuer, secret, otpAuthUri}
    API-->>User: 200 OK (JSON)
```

### <span style="color:hsl(80,80%,50%)">`/generate-qr` — render the enrollment QR code for an already-registered app</span>

```mermaid
sequenceDiagram
    actor User
    participant App as Authenticator App
    participant API as TotpController
    participant Svc as TotpService
    participant Repo as TotpSeedRepository
    participant DB as Postgres (totp_seed)
    participant QG as QrGenerator

    User->>API: POST /api/v1/totp/generate-qr {appId}
    API->>Svc: generateQr(appId)
    Svc->>Repo: findByAppId(appId)
    Repo->>DB: SELECT ... WHERE app_id = ?
    DB-->>Repo: seed row
    Svc->>QG: qrGenerator.generate(qrData)
    QG-->>Svc: PNG bytes
    Svc-->>API: {appId, issuer, otpAuthUri, qrCodeDataUri}
    API-->>User: 200 OK (JSON)
    User->>App: scan the QR
    Note over App: computes codes offline from here on
```

### <span style="color:hsl(300,70%,60%)">`/generate-code` — read the current numeric code for an already-registered app</span>

```mermaid
sequenceDiagram
    actor User
    participant API as TotpController
    participant Svc as TotpService
    participant Repo as TotpSeedRepository
    participant DB as Postgres (totp_seed)
    participant CG as CodeGenerator

    User->>API: POST /api/v1/totp/generate-code {appId}
    API->>Svc: generateOtp(appId)
    Svc->>Repo: findByAppId(appId)
    Repo->>DB: SELECT ... WHERE app_id = ?
    DB-->>Repo: seed row
    Svc->>CG: codeGenerator.generate(secret, time / 30)
    CG-->>Svc: 6-digit code
    Svc-->>API: {appId, code, validForSeconds}
    API-->>User: 200 OK (JSON)
```

### <span style="color:hsl(165,80%,45%)">`/validate-code` and `/validate-qr` — server looks the secret up itself</span>

```mermaid
sequenceDiagram
    actor User
    participant App as Authenticator App
    participant API as TotpController
    participant Svc as TotpService
    participant Repo as TotpSeedRepository
    participant DB as Postgres (totp_seed)
    participant Ver as CodeVerifier

    App->>App: code = HMAC-SHA1(secret, counter), truncated
    User->>API: POST /api/v1/totp/validate-code (or /validate-qr) {appId, code}
    API->>Svc: validate(appId, code)
    Svc->>Repo: findByAppId(appId)
    Repo->>DB: SELECT ... WHERE app_id = ?
    alt no seed found
        DB-->>Repo: no rows
        Svc-->>API: throw AppNotFoundException
        API-->>User: 404 Not Found (ApiError)
    else seed found
        DB-->>Repo: seed row
        Svc->>Ver: codeVerifier.isValidCode(secret, code)
        Ver-->>Svc: true | false
        opt code is valid
            Svc->>Repo: markStepUsed(appId, matched time step)
            Repo->>DB: UPDATE ... SET last_used_step = ? WHERE app_id = ? AND last_used_step < ?
            DB-->>Repo: 1 row = first use, 0 rows = replay
        end
        Svc-->>API: valid (false for a replay)
        API-->>User: 200 OK {"valid": true|false}
    end
```

### <span style="color:hsl(45,80%,50%)">Recovery codes — issue a batch, then redeem one</span>

```mermaid
sequenceDiagram
    actor User
    participant API as TotpController
    participant RSvc as RecoveryCodeService
    participant SeedRepo as TotpSeedRepository
    participant RCG as RecoveryCodeGenerator
    participant RRepo as RecoveryCodeRepository
    participant DB as Postgres (totp_recovery_code)

    User->>API: POST /recovery-codes/generate {appId, count?}
    API->>RSvc: generate(appId, count)
    RSvc->>SeedRepo: findByAppId(appId)
    alt no TOTP seed for this app
        SeedRepo-->>RSvc: null
        RSvc-->>API: throw AppNotFoundException
        API-->>User: 404 Not Found
    else seed exists
        RSvc->>RCG: generateCodes(count)
        RCG-->>RSvc: String[] codes
        RSvc->>RRepo: replaceAll(appId, codes)
        RRepo->>DB: DELETE old rows, INSERT new batch
        RSvc-->>API: codes
        API-->>User: 200 OK {appId, codes}
    end

    Note over User: later, device unavailable — user submits a recovery code instead
    User->>API: POST /recovery-codes/validate {appId, code}
    API->>RSvc: validate(appId, code)
    RSvc->>RRepo: redeem(appId, code)
    RRepo->>DB: UPDATE ... SET used=TRUE WHERE app_id=? AND code=? AND used=FALSE
    DB-->>RRepo: rows updated (0 or 1)
    RRepo-->>RSvc: true | false
    RSvc-->>API: valid
    API-->>User: 200 OK {"valid": true|false}
```

An `otpauth://` QR generated by this app (scan it with any authenticator to see it work):

<img src="image/totp-otpauth-qr.png" alt="TOTP provisioning QR code" width="160"/>

---

<a id="9-api-reference"></a>
## 9. 📚 <a name="h-09-api-reference"><img src="images/icons/heading/README/09-api-reference.svg" height="36" align="middle" alt="API reference"></a>

Swagger UI: `http://localhost:8096/swagger-ui.html` — an interactive form for all six endpoints
below, generated from the springdoc [`@Operation`][Operation]/[`@Schema`][Schema] annotations on
[`TotpController`](src/main/java/com/org/learning/totp/controller/TotpController.java) and the
DTOs.

### <span style="color:hsl(20,80%,58%)">`POST /api/v1/totp/register` — create/rotate an app's secret</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/register \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2"}'
```

```json
{
  "appId": "alice-iphone-15-authenticator-v2",
  "issuer": "learning-totp",
  "secret": "JBSWY3DPEHPK3PXP",
  "otpAuthUri": "otpauth://totp/alice-iphone-15-authenticator-v2?secret=JBSWY3DPEHPK3PXP&issuer=learning-totp&algorithm=SHA1&digits=6&period=30"
}
```

`issuer` is optional (defaults to `learning-totp`). The secret is persisted against `appId` —
calling this again for the same app id **rotates** it. `400` (`ApiError`) if `appId` is blank.

### <span style="color:hsl(80,80%,50%)">`POST /api/v1/totp/generate-qr` — enrollment QR code for an already-registered app</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/generate-qr \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2"}'
```

```json
{
  "appId": "alice-iphone-15-authenticator-v2",
  "issuer": "learning-totp",
  "otpAuthUri": "otpauth://totp/alice-iphone-15-authenticator-v2?secret=JBSWY3DPEHPK3PXP&issuer=learning-totp&algorithm=SHA1&digits=6&period=30",
  "qrCodeDataUri": "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA..."
}
```

`qrCodeDataUri` can be dropped straight into an `<img src="...">` tag. `404` (`ApiError`) if
`/register` was never called for `appId`.

### <span style="color:hsl(300,70%,60%)">`POST /api/v1/totp/generate-code` — the current numeric code for an already-registered app</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/generate-code \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2"}'
```

```json
{ "appId": "alice-iphone-15-authenticator-v2", "code": "482913", "validForSeconds": 12 }
```

`code` is the code for the *current* time step, computed via the auto-configured [`CodeGenerator`][CodeGenerator] —
the same value an enrolled authenticator app would be showing right now. `validForSeconds` counts
down from 30 to 1 as the 30-second window (`totp.time.period`) elapses, then a new code takes over.
`404` (`ApiError`) if `/register` was never called for `appId`.

### <span style="color:hsl(165,80%,45%)">`POST /api/v1/totp/validate-qr` — check a code from an app enrolled via `/generate-qr`</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/validate-qr \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2", "code": "123456"}'
```

```json
{ "valid": true }
```

### <span style="color:hsl(45,80%,50%)">`POST /api/v1/totp/validate-code` — check a code against the saved secret for an app</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/validate-code \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2", "code": "123456"}'
```

```json
{ "valid": true }
```

`/validate-code` and `/validate-qr` run the exact same check — separate routes, identical logic, since
validation doesn't depend on how the app was enrolled. A wrong code is `200 { "valid": false }`,
not an error. `404` (`ApiError`) if `/register` was never called for `appId`. `400` if
`appId`/`code` is blank or `code` isn't numeric.

### <span style="color:hsl(260,60%,65%)">`POST /api/v1/totp/recovery-codes/generate` — issue one-time backup codes</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/recovery-codes/generate \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2", "count": 10}'
```

```json
{
  "appId": "alice-iphone-15-authenticator-v2",
  "codes": ["tf8i-exmo-3lcb-slkm", "boyv-yq75-z99k-r308", "..."]
}
```

`count` is optional (default `10`, max `20`). Requires an existing TOTP secret for `appId` —
`404` (`ApiError`) otherwise. Calling this again **replaces** the previous batch — codes are
returned once and never retrievable again.

### <span style="color:hsl(120,60%,45%)">`POST /api/v1/totp/recovery-codes/validate` — redeem a recovery code</span>

```bash
curl -s -X POST http://localhost:8096/api/v1/totp/recovery-codes/validate \
  -H "Content-Type: application/json" \
  -d '{"appId": "alice-iphone-15-authenticator-v2", "code": "tf8i-exmo-3lcb-slkm"}'
```

```json
{ "valid": true }
```

`valid` is `true` only the *first* time a given code is submitted — a second attempt with the same
code, a wrong code, or an unknown app all return `{"valid": false}`, `200`, indistinguishably.

An Insomnia collection covering all six endpoints is at `insomnia-collection.json`.

---

<a id="10-data-model"></a>
## 10. 🗄️ <a name="h-10-data-model"><img src="images/icons/heading/README/10-data-model.svg" height="36" align="middle" alt="Data model"></a>

Two tables, migrated by Flyway on startup (`src/main/resources/db/migration/`), originally created
keyed by `device_id` (`V1`/`V2`) and renamed to `app_id` by `V3` — see [§6](#6-why-registration-is-a-separate-step)
for why:

**`totp_seed`** (`V1__create_totp_seed.sql`, renamed by `V3`, `last_used_step` added by `V4`) — one row
per registered app install:

| Column           | Type           | Notes                                                                         |
|------------------|----------------|-------------------------------------------------------------------------------|
| `id`             | `BIGSERIAL`    | primary key                                                                   |
| `app_id`         | `VARCHAR(100)` | `NOT NULL UNIQUE`                                                             |
| `issuer`         | `VARCHAR(100)` | `NOT NULL`                                                                    |
| `secret`         | `VARCHAR(64)`  | `NOT NULL` — Base32, stored as-is                                             |
| `created_at`     | `TIMESTAMPTZ`  | `NOT NULL DEFAULT NOW()`, refreshed on rotation                               |
| `last_used_step` | `BIGINT`       | time step of the last accepted code, the replay guard (§5); reset on rotation |

**`totp_recovery_code`** (`V2__create_totp_recovery_code.sql`, renamed by `V3`) — many rows per app:

| Column       | Type           | Notes                                              |
|--------------|----------------|------------------------------------------------------|
| `id`         | `BIGSERIAL`    | primary key                                          |
| `app_id`     | `VARCHAR(100)` | `NOT NULL`, `REFERENCES totp_seed (app_id) ON DELETE CASCADE` |
| `code`       | `VARCHAR(32)`  | `NOT NULL`, unique per `(app_id, code)`              |
| `used`       | `BOOLEAN`      | `NOT NULL DEFAULT FALSE`                             |
| `used_at`    | `TIMESTAMPTZ`  | set by `redeem()` when a code is spent               |
| `created_at` | `TIMESTAMPTZ`  | `NOT NULL DEFAULT NOW()`                             |

`ON DELETE CASCADE` means an app's recovery codes are removed automatically if its `totp_seed`
row is ever deleted directly — there's no code path that does that today (`/register` upserts, it
never deletes), but the constraint keeps the two tables consistent if one is added later.

---

<a id="11-configuration-reference"></a>
## 11. ⚙️ <a name="h-11-configuration-reference"><img src="images/icons/heading/README/11-configuration-reference.svg" height="36" align="middle" alt="Configuration reference"></a>

All `totp.*` properties are bound by the starter's own [`TotpProperties`][TotpProperties]
([`@ConfigurationProperties(prefix = "totp")`][ConfigurationProperties]) — see [§3](#3-how-the-starter-auto-configures-totp)
for exactly which bean each one feeds.

| Property                 | Meaning                                    | Library default  | This project     |
|----------------------------|---------------------------------------------|-------------------|-------------------|
| `totp.secret.length`       | Characters in a newly generated secret       | `32`              | `32`              |
| `totp.code.length`         | Digits in a generated/validated code         | `6`               | `6`               |
| `totp.time.period`         | Seconds per time step                        | `30`              | `30` — Google Authenticator ignores any other value |
| `totp.time.discrepancy`    | +/- time steps tolerated during validation   | `1`               | `1`               |
| `server.port`              | —                                             | —                | `8096`            |
| `spring.datasource.url`    | via `POSTGRES_HOST`/`POSTGRES_PORT`/`POSTGRES_DB` | —           | `jdbc:postgresql://localhost:5433/totp` |
| `spring.datasource.username` | via `POSTGRES_USER`                        | —                | `totp`            |
| `spring.datasource.password` | via `POSTGRES_PASSWORD`                    | —                | `totp`            |

Changing the hashing algorithm or time source isn't a property — the starter expects a bean
override instead (see [`TotpAutoConfiguration`][TotpAutoConfiguration]'s [`@ConditionalOnMissingBean`][ConditionalOnMissingBean] methods in
[§3](#3-how-the-starter-auto-configures-totp)):

```java
@Bean
public HashingAlgorithm hashingAlgorithm() {
    return HashingAlgorithm.SHA256; // overrides the starter's SHA1 default
}

@Bean
public TimeProvider timeProvider() {
    return new NtpTimeProvider("pool.ntp.org"); // overrides SystemTimeProvider
}
```

Define either bean anywhere in this application's context (e.g. alongside `TotpStarterConfig`) and
`@ConditionalOnMissingBean` means the starter backs off automatically — no property to flip.

---

<a id="12-project-structure"></a>
## 12. 🤖 <a name="h-12-project-structure"><img src="images/icons/heading/README/12-project-structure.svg" height="36" align="middle" alt="Project structure"></a>

```
src/main/java/com/org/learning/totp/
  LearningTotpApplication.java

  config/
    TotpStarterConfig.java             @Import(TotpAutoConfiguration.class) — see §4

  domain/
    TotpSeed.java                      persisted row: appId, issuer, secret, createdAt

  repository/
    TotpSeedRepository.java            upsert() / findByAppId() / markStepUsed()
    RecoveryCodeRepository.java        replaceAll() / redeem()

  service/
    TotpService.java                   register() / generateQr() / generateOtp() / validate()
    RecoveryCodeService.java           generate() / validate() — requires an existing seed

  controller/
    TotpController.java                POST /api/v1/totp/{register,generate-qr,generate-code,validate-qr,validate-code,recovery-codes/generate,recovery-codes/validate}
    GlobalExceptionHandler.java        maps exceptions to ApiError

  dto/
    RegisterDeviceRequest.java / RegisterDeviceResponse.java
    AppIdRequest.java / GenerateQrResponse.java / GenerateOtpResponse.java
    ValidateTotpRequest.java / ValidateTotpResponse.java
    GenerateRecoveryCodesRequest.java / GenerateRecoveryCodesResponse.java
    ValidateRecoveryCodeRequest.java / ValidateRecoveryCodeResponse.java
    ApiError.java

  exception/
    QrCodeRenderException.java         wraps the checked QrGenerationException
    OtpGenerationException.java        wraps the checked CodeGenerationException
    AppNotFoundException.java          -> 404

src/main/resources/
  application.yaml                     datasource, totp.*, springdoc.*
  db/migration/
    V1__create_totp_seed.sql
    V2__create_totp_recovery_code.sql
    V3__rename_device_id_to_app_id.sql
    V4__add_totp_last_used_step.sql

src/test/java/com/org/learning/totp/
  LearningTotpApplicationTests.java    Testcontainers-backed context load
  controller/TotpControllerTest.java   full-context test — no mocks, real starter beans + real Postgres
  repository/TotpSeedRepositoryTest.java

docker-compose.yml                     Postgres 19beta3 on localhost:5433
```

---

<a id="13-error-handling"></a>
## 13. ⚠️ <a name="h-13-error-handling"><img src="images/icons/heading/README/13-error-handling.svg" height="36" align="middle" alt="Error handling"></a>

[`GlobalExceptionHandler`](src/main/java/com/org/learning/totp/controller/GlobalExceptionHandler.java)
maps every exception escaping `TotpController` to a shared `ApiError` JSON shape (`timestamp`,
`status`, `error`, `message`):

| Exception                                                                    | HTTP status                        |
|------------------------------------------------------------------------------|------------------------------------|
| [`MethodArgumentNotValidException`][MethodArgumentNotValidException]         | 400 Bad Request                    |
| `AppNotFoundException`                                                       | 404 Not Found                      |
| `QrCodeRenderException`                                                      | 500 Internal Server Error (logged) |
| `OtpGenerationException`                                                     | 500 Internal Server Error (logged) |
| Spring MVC's own exceptions: malformed JSON, wrong method, unknown path, ... | their own 4xx: 400, 405, 404, ...  |
| anything else                                                                | 500 Internal Server Error (logged) |

---

<a id="14-running"></a>
## 14. 🚀 <a name="h-14-running"><img src="images/icons/heading/README/14-running.svg" height="36" align="middle" alt="Running"></a>

```bash
# 1. Start Postgres (postgres:19beta3 on localhost:5433)
docker compose up -d

# 2. Run the application — Flyway migrates totp_seed / totp_recovery_code automatically
mvn spring-boot:run
```

PostgreSQL 19 betas don't share an on-disk format: a data volume created by a different beta
won't start on this one until you recreate it (`docker compose down -v`) or dump and restore it.

Swagger UI: `http://localhost:8096/swagger-ui.html`

---

<a id="15-testing"></a>
## 15. 🧪 <a name="h-15-testing"><img src="images/icons/heading/README/15-testing.svg" height="36" align="middle" alt="Testing"></a>

```bash
mvn test
```

Every test in this project runs against a real Postgres via Testcontainers (`postgres:18-alpine`)
— nothing is mocked, so these are the tests that actually prove
[§4](#4-the-gotcha-the-starter-doesnt-auto-configure-out-of-the-box)'s fix and the persistence
layer both work, not just that the code compiles. Requires a running Docker daemon.

[`TotpControllerTest`](src/test/java/com/org/learning/totp/controller/TotpControllerTest.java):

- `registerReturnsASecretAndAnOtpAuthUri` — asserts the secret matches a 32-char Base32 pattern.
- `generateQrForARegisteredAppReturnsAScannableQrCode` / `generateQrForAnUnregisteredAppReturns404`
  — `/generate-qr`/`/generate-code` require a prior `/register`.
- `generateReturnsTheCurrentNumericCodeAndItValidatesSuccessfully` — registers an app,
  independently recomputes the current code via the auto-configured [`CodeGenerator`][CodeGenerator]/[`TimeProvider`][TimeProvider]
  beans, asserts `/generate-code` returns that exact code, and that `/validate-code` accepts it.
- `validateQrAndValidateAgreeOnTheSameCode` — both validate routes accept the same current code.
- `aCodeCannotBeReplayed` — an accepted code is rejected the second time (RFC 6238 §5.2).
- `malformedJsonIsABadRequestNotAServerError` / `aWrongMethodIsMethodNotAllowedNotAServerError` /
  `anUnknownPathIsNotFoundNotAServerError` — client mistakes get their 4xx, not a 500.
- `validateWithAWrongCodeReturnsFalseNotAnError` / `validateForAnUnregisteredAppReturns404` /
  `registerWithABlankAppIdReturns400` — the non-happy paths.
- `recoveryCodesCanBeGeneratedAndEachRedeemedExactlyOnce` — generates a batch, redeems the first
  code successfully, then asserts the *same* code fails the second time.
- `generatingRecoveryCodesForAnUnregisteredAppReturns404` — the app-must-exist-first rule.

[`TotpSeedRepositoryTest`](src/test/java/com/org/learning/totp/repository/TotpSeedRepositoryTest.java)
tests the JDBC layer in isolation (no web layer): upsert-then-find round trip, secret rotation on
conflict, `null` (not an exception) for a missing app, and `markStepUsed` accepting only newer time
steps (reset when the secret rotates).

<!-- Library classes mentioned above, linked to their source at the versions this project builds with. -->

[AutoConfiguration]: https://github.com/spring-projects/spring-boot/blob/v4.1.1/core/spring-boot-autoconfigure/src/main/java/org/springframework/boot/autoconfigure/AutoConfiguration.java
[Bean]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-context/src/main/java/org/springframework/context/annotation/Bean.java
[CodeGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/CodeGenerator.java
[CodeVerifier]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/CodeVerifier.java
[ConditionalOnClass]: https://github.com/spring-projects/spring-boot/blob/v4.1.1/core/spring-boot-autoconfigure/src/main/java/org/springframework/boot/autoconfigure/condition/ConditionalOnClass.java
[ConditionalOnMissingBean]: https://github.com/spring-projects/spring-boot/blob/v4.1.1/core/spring-boot-autoconfigure/src/main/java/org/springframework/boot/autoconfigure/condition/ConditionalOnMissingBean.java
[Configuration]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-context/src/main/java/org/springframework/context/annotation/Configuration.java
[ConfigurationProperties]: https://github.com/spring-projects/spring-boot/blob/v4.1.1/core/spring-boot/src/main/java/org/springframework/boot/context/properties/ConfigurationProperties.java
[EnableConfigurationProperties]: https://github.com/spring-projects/spring-boot/blob/v4.1.1/core/spring-boot/src/main/java/org/springframework/boot/context/properties/EnableConfigurationProperties.java
[HashingAlgorithm]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/HashingAlgorithm.java
[Import]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-context/src/main/java/org/springframework/context/annotation/Import.java
[JdbcTemplate]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-jdbc/src/main/java/org/springframework/jdbc/core/JdbcTemplate.java
[MethodArgumentNotValidException]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-web/src/main/java/org/springframework/web/bind/MethodArgumentNotValidException.java
[NoSuchBeanDefinitionException]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-beans/src/main/java/org/springframework/beans/factory/NoSuchBeanDefinitionException.java
[Operation]: https://github.com/swagger-api/swagger-core/blob/v2.2.55/modules/swagger-annotations/src/main/java/io/swagger/v3/oas/annotations/Operation.java
[QrDataFactory]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/qr/QrDataFactory.java
[QrGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/qr/QrGenerator.java
[RecoveryCodeGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/recovery/RecoveryCodeGenerator.java
[Schema]: https://github.com/swagger-api/swagger-core/blob/v2.2.55/modules/swagger-annotations/src/main/java/io/swagger/v3/oas/annotations/media/Schema.java
[SecretGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/secret/SecretGenerator.java
[TimeProvider]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/time/TimeProvider.java
[TotpAutoConfiguration]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpAutoConfiguration.java
[TotpProperties]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpProperties.java
[ZxingPngQrGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/qr/ZxingPngQrGenerator.java
