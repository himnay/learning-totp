# <span style="color:hsl(201,80%,58%)">learning-totp — one-time codes with Spring Boot</span>

<img src="image/spring-logo.png" alt="Spring" width="70"/>

This project is the server side of an authenticator app. It gives an app its secret, shows that secret
as a QR code, checks the 6-digit codes the app produces, and issues recovery codes for the day the phone
is lost.

The TOTP work is done by the library [`dev.samstevens.totp`](https://github.com/samdjstevens/java-totp).
Its Spring Boot starter creates the objects from settings in `application.yaml`, and this project stores
the secrets and recovery codes in Postgres. The sibling
[`learning-utility`](https://github.com/himnay/learning-utility) uses the same library without the
starter, and adds encryption of the secret and a limit on attempts.

> This is a teaching project. Its endpoints have no login, and one of them hands out the current code.
> [Section 9](#9-what-a-production-system-needs-on-top) lists what a real system needs on top.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. 💡 [How TOTP works](#1-how-totp-works)
2. 🏗️ [What this project does](#2-what-this-project-does)
3. 📱 [Enrolling an app](#3-enrolling-an-app)
4. 🔐 [Checking a code](#4-checking-a-code)
5. 🔑 [Recovery codes](#5-recovery-codes)
6. ⚠️ [Using the starter on a modern Spring Boot](#6-using-the-starter-on-a-modern-spring-boot)
7. 🚀 [Running and testing](#7-running-and-testing)
8. 📚 [Reference](#8-reference)
9. 🛡️ [What a production system needs on top](#9-what-a-production-system-needs-on-top)

---

<a id="1-how-totp-works"></a>
## 1. 💡 <a name="h-01-how-totp-works"><img src="images/icons/heading/README/01-how-totp-works.svg" height="36" align="middle" alt="How TOTP works"></a>

A password can be stolen without its owner noticing. A second factor asks for something else: proof that
you have your phone. TOTP (Time-based One-Time Password,
[RFC 6238](https://datatracker.ietf.org/doc/html/rfc6238)) gives that proof without any connection
between phone and server.

**The idea:** both sides know the same secret and the same time. Each computes a short code from the two.
If the codes match, the phone must hold the secret.

<img src="images/diagrams/readme-01-how-totp-works.jpg" width="478" alt="How TOTP works">

1. **The secret** is random, and written in Base32 so that a person can type it if scanning fails. Phone
   and server each keep a copy.
2. **The counter** is the number of 30-second steps since 1970. Phone and server get the same number from
   their own clocks.
3. **The HMAC** mixes secret and counter. Someone who sees a code can't compute the secret, or the next
   code, from it.
4. **Shortening** turns the 20 bytes into something a person can type. The last half-byte says where to
   read 4 bytes, and the last 6 digits of that number are the code. Zeros in front are kept.

Steps 3 and 4 are an older standard, HOTP ([RFC 4226](https://datatracker.ietf.org/doc/html/rfc4226)).
TOTP is HOTP with the time as its counter.

---

<a id="2-what-this-project-does"></a>
## 2. 🏗️ <a name="h-02-what-this-project-does"><img src="images/icons/heading/README/02-what-this-project-does.svg" height="36" align="middle" alt="What this project does"></a>

There are seven endpoints, all `POST` under `/api/v1/totp`:

<img src="images/tables/README/there-are-seven-endpoints-all-post-under-api-v1-to.webp" width="700" alt="Table: There are seven endpoints, all POST under /api/v1/totp (/register, /generate-qr, /generate-code, /validate-code, /validate-qr, /recovery-codes/generate, /recovery-codes/validate)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: There are seven endpoints, all POST under /api/v1/totp -->
| Endpoint                   | What it does                                                     |
|----------------------------|------------------------------------------------------------------|
| `/register`                | creates a secret for an app, or replaces the one it has          |
| `/generate-qr`             | shows the stored secret as a QR code                             |
| `/generate-code`           | returns the code the phone is showing now (for trying things out) |
| `/validate-code`           | checks a code                                                    |
| `/validate-qr`             | the same check under a second name                               |
| `/recovery-codes/generate` | issues a new batch of recovery codes                             |
| `/recovery-codes/validate` | redeems one recovery code                                        |

</details>

Every request names an `appId`. It stands for one installed authenticator app, not for a phone, because
one phone can hold several, each with its own secret.

<img src="images/diagrams/readme-02-what-this-project-does.jpg" width="1000" alt="What this project does">

The services receive the library's objects by constructor injection and never create one themselves.
[Section 6](#6-using-the-starter-on-a-modern-spring-boot) shows where those beans come from. The two
repositories are plain SQL through Spring's `JdbcTemplate`.

---

<a id="3-enrolling-an-app"></a>
## 3. 📱 <a name="h-03-enrolling-an-app"><img src="images/icons/heading/README/03-enrolling-an-app.svg" height="36" align="middle" alt="Enrolling an app"></a>

Enrolling means getting one secret into two places: the server's database and the phone.

<img src="images/diagrams/readme-03-enrolling-an-app.jpg" width="1000" alt="Enrolling an app">

The QR code is only a picture of a URI that carries the secret and the settings:

```text
otpauth://totp/alice-iphone-15-authenticator-v2?secret=…&issuer=learning-totp&algorithm=SHA1&digits=6&period=30
```

This one was made by the app, for a demo account. Scan it with any authenticator to see it work:

<img src="image/totp-otpauth-qr.png" alt="TOTP provisioning QR code" width="160"/>

Registering and showing the QR code are separate calls, because they are different acts. `/register`
**changes** the secret every time it is called, so calling it again for the same `appId` makes the codes
on the old phone useless. That is what "reset my 2FA" does. `/generate-qr` only **reads** the secret, and
returns `404` if the app was never registered. Recovery codes are not touched by a new registration.

**Keep the period at 30 seconds.** This project once used 60. The URI announced it correctly, but Google
Authenticator ignores `period` and always counts 30-second steps, so the server rejected its codes.

---

<a id="4-checking-a-code"></a>
## 4. 🔐 <a name="h-04-checking-a-code"><img src="images/icons/heading/README/04-checking-a-code.svg" height="36" align="middle" alt="Checking a code"></a>

The request holds only `appId` and `code`. The server looks up the secret itself, so the caller never
sends it.

<img src="images/diagrams/readme-04-checking-a-code.jpg" width="1000" alt="Checking a code">

A correct verifier needs more than a comparison, and three details matter here.

**Clocks are never exactly equal.** The server accepts the code of the current step and of one step before
and after (`totp.time.discrepancy: 1`). A code therefore works for about 90 seconds in total. A wider
window forgives worse clocks, but gives an attacker more correct codes to guess.

**A code counts only once.** Without this rule, someone who reads a code over your shoulder could use it
until the window closes. RFC 6238 (§5.2) forbids accepting it a second time. `TotpService` works out
which time step the code belongs to and stores that step:

```sql
UPDATE totp_seed SET last_used_step = ?
WHERE app_id = ? AND (last_used_step IS NULL OR last_used_step < ?)
```

The check and the write are one statement. If the same code arrives twice at the same moment, only one
request changes the row, and the other gets `valid: false`. A new registration clears the stored step.

**The comparison takes the same time for every wrong code.** The library's verifier and
`MessageDigest.isEqual` always look at all the characters. A comparison that stops at the first
difference would reveal through its timing how many leading digits were right.

`/validate-qr` and `/validate-code` run exactly this check. How the secret reached the phone makes no
difference to the code.

---

<a id="5-recovery-codes"></a>
## 5. 🔑 <a name="h-05-recovery-codes"><img src="images/icons/heading/README/05-recovery-codes.svg" height="36" align="middle" alt="Recovery codes"></a>

If the phone is lost, the secret on it is lost too. Recovery codes are the way back in: a list of random
codes, issued while everything still works, that the user keeps somewhere safe. A code looks like
`tf8i-exmo-3lcb-slkm`: 16 characters from 36 possible ones, about 82 bits, far too many to guess.

<img src="images/diagrams/readme-05-recovery-codes.jpg" width="1000" alt="Recovery codes">

- **A new batch replaces the old one completely.** Deleting and inserting happen in one transaction, so
  an error in between leaves the old codes working instead of none. The transaction first locks the app's
  row in `totp_seed`. Two calls at the same moment then take turns, and only the batch issued last stays
  valid.
- **Each code works once.** As with the TOTP codes, one `UPDATE … WHERE used = FALSE` both checks and
  marks it, so two simultaneous attempts can't both succeed.
- **The answer doesn't say why.** A wrong code, a used code and an unknown app all return
  `{"valid": false}`, so an attacker learns nothing from a failed attempt.

---

<a id="6-using-the-starter-on-a-modern-spring-boot"></a>
## 6. ⚠️ <a name="h-06-using-the-starter-on-a-modern-spring-boot"><img src="images/icons/heading/README/06-using-the-starter-on-a-modern-spring-boot.svg" height="36" align="middle" alt="Using the starter on a modern Spring Boot"></a>

A Spring Boot starter normally needs no code: you add the dependency and its beans appear. With this
starter on Spring Boot 3 or 4, **nothing appears**, and startup fails because there is no
`SecretGenerator` bean to inject into `TotpService`.

The reason is where Spring Boot looks for auto-configuration classes. Older versions read
`META-INF/spring.factories`. Since 3.0 they read only
`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`. The starter's last
release, 1.7.1 from November 2020 (still the latest as of 2026), has only the old file.

The configuration class inside the jar still works. It only has to be named, which is what
[`TotpStarterConfig`](src/main/java/com/org/learning/totp/config/TotpStarterConfig.java) does:

```java
@Configuration
@Import(TotpAutoConfiguration.class)
public class TotpStarterConfig {}
```

[`TotpAutoConfiguration`][TotpAutoConfiguration] then creates eight beans and fills them from the
`totp.*` settings:

<img src="images/tables/README/using-the-starter-on-a-modern-spring-boot.webp" width="700" alt="Table: Using the starter on a modern Spring Boot (SecretGenerator, QrDataFactory, QrGenerator, CodeGenerator, CodeVerifier, RecoveryCodeGenerator, HashingAlgorithm, TimeProvider)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Using the starter on a modern Spring Boot -->
| Bean                                             | What it is for                    | Setting it uses                              |
|--------------------------------------------------|-----------------------------------|----------------------------------------------|
| [`SecretGenerator`][SecretGenerator]             | random Base32 secrets             | `totp.secret.length`                         |
| [`QrDataFactory`][QrDataFactory]                 | builds the `otpauth://` URI       | `totp.code.length`, `totp.time.period`       |
| [`QrGenerator`][QrGenerator]                     | draws it as a PNG, with ZXing     | —                                            |
| [`CodeGenerator`][CodeGenerator]                 | computes a code                   | `totp.code.length`                           |
| [`CodeVerifier`][CodeVerifier]                   | checks a code within the window   | `totp.time.period`, `totp.time.discrepancy`  |
| [`RecoveryCodeGenerator`][RecoveryCodeGenerator] | random recovery codes             | —                                            |
| [`HashingAlgorithm`][HashingAlgorithm]           | SHA-1                             | —                                            |
| [`TimeProvider`][TimeProvider]                   | the system clock                  | —                                            |

</details>

`TotpService` reads the period and the discrepancy from the same [`TotpProperties`][TotpProperties]
object, so its own calculations always agree with the verifier.

Each bean is marked `@ConditionalOnMissingBean`: define your own bean of that type and the starter's
version steps aside. For example, this switches everything to SHA-256:

```java
@Bean
public HashingAlgorithm hashingAlgorithm() {
    return HashingAlgorithm.SHA256;
}
```

Try that only with an authenticator you have tested. Many support SHA-1 only, and SHA-1 is still fine
inside an HMAC, because the known attacks on it find collisions and an HMAC doesn't depend on those.

---

<a id="7-running-and-testing"></a>
## 7. 🚀 <a name="h-07-running-and-testing"><img src="images/icons/heading/README/07-running-and-testing.svg" height="36" align="middle" alt="Running and testing"></a>

You need Java 27, Maven and Docker.

```bash
mvn spring-boot:run       # creates the tables, then listens on port 8096
```

The database is the PostgreSQL 19 installed on the machine itself: `localhost:5432`, database `postgres`, user and password `admin`. All my projects share it, and the tables of this one are in the schema `totp`. On a new machine, [install PostgreSQL](https://www.postgresql.org/download/) and create the user with `sudo -u postgres psql -c "create role admin superuser login password 'admin'"`.

Then enroll an app and check a code:

```bash
API=http://localhost:8096/api/v1/totp
JSON='Content-Type: application/json'

curl -s $API/register      -H "$JSON" -d '{"appId": "alice-iphone-15-authenticator-v2"}'
curl -s $API/generate-code -H "$JSON" -d '{"appId": "alice-iphone-15-authenticator-v2"}'

# put the code you just got in here; the second time you send it, it is refused
curl -s $API/validate-code -H "$JSON" -d '{"appId": "alice-iphone-15-authenticator-v2", "code": "123456"}'
```

All seven endpoints can also be tried in Swagger UI at `http://localhost:8096/swagger-ui.html`, or with
the Insomnia collection in `insomnia-collection.json`.

If Postgres doesn't start and the volume was created by a beta of PostgreSQL 19, its files have an older
format. Dump and restore the data, or drop the volume with `docker compose down -v`.

**Tests** run with `mvn test`. They start a real Postgres (`postgres:18-alpine`) in Docker through
Testcontainers, and nothing is mocked:

- [`TotpControllerTest`](src/test/java/com/org/learning/totp/controller/TotpControllerTest.java) sends
  requests through the whole application: enrolling, right, wrong and replayed codes, recovery codes, and
  the error answers.
- [`TotpSeedRepositoryTest`](src/test/java/com/org/learning/totp/repository/TotpSeedRepositoryTest.java)
  covers replacing a secret and accepting only newer time steps.
- [`RecoveryCodeRepositoryTest`](src/test/java/com/org/learning/totp/repository/RecoveryCodeRepositoryTest.java)
  covers a batch replacement that fails halfway, and several at the same moment.

<a id="logs-in-splunk"></a>
### <span style="color:hsl(100,80%,45%)">Logs in Splunk</span>

The application writes its log to the console as text, and as JSON to `logs/learning-totp.log`. Splunk can collect this file and make it searchable. The code doesn't know about Splunk.

Splunk starts only when you accept its [General Terms](https://www.splunk.com/en_us/legal/splunk-general-terms.html). If you do, copy `.env.example` to `.env` and remove the `#` before the two settings. Then:

```bash
docker compose up -d splunk        # the first start takes a minute or two
docker compose rm -sfv splunk      # stop it and delete what it has collected
```

Open http://localhost:8000 (`admin` / `observability`), choose "Search & Reporting" and search for `index=services`. `index=services level=ERROR` shows only the errors.

Splunk reads the folder `logs` of this repo. Start the application in the main folder of the repo, or set `LOG_DIR`. All `learning-*` projects use port 8000 for Splunk, so run it for one project at a time. [learning-observability](https://github.com/himnay/learning-observability#9-logs-in-splunk) explains how it works, and how it is done in production.

---

<a id="8-reference"></a>
## 8. 📚 <a name="h-08-reference"><img src="images/icons/heading/README/08-reference.svg" height="36" align="middle" alt="Reference"></a>

### <span style="color:hsl(20,80%,58%)">Requests and responses</span>

<img src="images/tables/README/requests-and-responses.webp" width="700" alt="Table: Requests and responses (/register, /generate-qr, /generate-code, /validate-code, /validate-qr, /recovery-codes/generate, /recovery-codes/validate)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Requests and responses -->
| Endpoint                   | Request             | Response                                          | If the app isn't registered |
|----------------------------|---------------------|---------------------------------------------------|-----------------------------|
| `/register`                | `appId`, `issuer`?  | `appId`, `issuer`, `secret`, `otpAuthUri`         | registers it                |
| `/generate-qr`             | `appId`             | `appId`, `issuer`, `otpAuthUri`, `qrCodeDataUri`  | `404`                       |
| `/generate-code`           | `appId`             | `appId`, `code`, `validForSeconds`                | `404`                       |
| `/validate-code`, `/validate-qr` | `appId`, `code` | `valid`                                         | `404`                       |
| `/recovery-codes/generate` | `appId`, `count`?   | `appId`, `codes`                                  | `404`                       |
| `/recovery-codes/validate` | `appId`, `code`     | `valid`                                           | `valid: false`              |

</details>

Fields with `?` are optional. `issuer` is the name the authenticator shows, by default `learning-totp`.
`count` is 1 to 20, by default 10. `appId` and `issuer` can be up to 100 characters long. `qrCodeDataUri`
can be used directly as the `src` of an HTML `<img>`.

### <span style="color:hsl(80,80%,50%)">Errors</span>

A wrong code is not an error: it is `200` with `valid: false`. Real errors all have the same body
(`timestamp`, `status`, `error`, `message`), built in
[`GlobalExceptionHandler`](src/main/java/com/org/learning/totp/controller/GlobalExceptionHandler.java):

<img src="images/tables/README/errors.webp" width="700" alt="Table: Errors (a field is missing or too long, a TOTP code is not numeric, or count is not 1 to 20, the app isn't registered, malformed JSON, wrong method, unknown path, drawing the QR code or computing a code …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Errors -->
| Cause                                                             | Status             |
|-------------------------------------------------------------------|--------------------|
| a field is missing or too long, a TOTP code is not numeric, or `count` is not 1 to 20 | `400` |
| the app isn't registered                                          | `404`              |
| malformed JSON, wrong method, unknown path                        | `400`, `405`, `404` |
| drawing the QR code or computing a code failed                    | `500`              |
| anything unexpected                                               | `500`, with details only in the log |

</details>

### <span style="color:hsl(300,70%,60%)">Tables</span>

Flyway creates both tables at startup from `src/main/resources/db/migration/`. The first two scripts
called the key `device_id`, and `V3` renamed it to `app_id`.

`totp_seed`, one row per registered app:

<img src="images/tables/README/totp-seed-one-row-per-registered-app.webp" width="700" alt="Table: Table totp_seed: one row per registered app (id, app_id, issuer, secret, created_at, last_used_step)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Table totp_seed: one row per registered app -->
| Column           | Type                   | Notes                                                |
|------------------|------------------------|------------------------------------------------------|
| `id`             | `BIGSERIAL`            | primary key                                          |
| `app_id`         | `VARCHAR(100)`, unique |                                                      |
| `issuer`         | `VARCHAR(100)`         |                                                      |
| `secret`         | `VARCHAR(64)`          | Base32, not encrypted                                |
| `created_at`     | `TIMESTAMPTZ`          | set again when the secret is replaced                |
| `last_used_step` | `BIGINT`               | time step of the last accepted code, empty at first  |

</details>

`totp_recovery_code`, one row per issued code. The rows disappear with the app's `totp_seed` row:

<img src="images/tables/README/tables.webp" width="700" alt="Table: Tables (id, app_id, code, used, used_at, created_at)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tables -->
| Column       | Type           | Notes                                 |
|--------------|----------------|---------------------------------------|
| `id`         | `BIGSERIAL`    | primary key                           |
| `app_id`     | `VARCHAR(100)` | refers to `totp_seed`                 |
| `code`       | `VARCHAR(32)`  | unique per app, not hashed            |
| `used`       | `BOOLEAN`      |                                       |
| `used_at`    | `TIMESTAMPTZ`  | when it was redeemed                  |
| `created_at` | `TIMESTAMPTZ`  |                                       |

</details>

### <span style="color:hsl(165,80%,45%)">Settings</span>

The four `totp.*` values are also the library's defaults. They are written out in `application.yaml` so
that they are easy to find.

<img src="images/tables/README/settings.webp" width="700" alt="Table: Settings (totp.secret.length, totp.code.length, totp.time.period, totp.time.discrepancy, server.port)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Settings -->
| Setting                  | Value  | Meaning                                                              |
|--------------------------|--------|----------------------------------------------------------------------|
| `totp.secret.length`     | `32`   | characters in a new secret                                           |
| `totp.code.length`       | `6`    | digits in a code                                                     |
| `totp.time.period`       | `30`   | seconds per time step, see [section 3](#3-enrolling-an-app)          |
| `totp.time.discrepancy`  | `1`    | steps accepted before and after the current one                      |
| `server.port`            | `8096` |                                                                      |

</details>

The database is `postgres` on `localhost:5432`, with user and password `admin`. The environment variables
`POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD` override that.

### <span style="color:hsl(45,80%,50%)">Versions and code layout</span>

Java 27, Spring Boot 4.1.2 (as of 2026) and `totp-spring-boot-starter` 1.7.1. Versions come from the
parent `super-pom` and `learning-bom`, so `pom.xml` doesn't name any for its dependencies.

```text
src/main/java/com/org/learning/totp/
  config/       TotpStarterConfig: brings the starter's beans in
  controller/   the endpoints, and the mapping of exceptions to answers
  service/      TotpService, RecoveryCodeService
  repository/   the SQL for the two tables
  domain/       TotpSeed: one row of totp_seed
  dto/          request and response bodies
  exception/
src/main/resources/db/migration/   the Flyway scripts
```

---

<a id="9-what-a-production-system-needs-on-top"></a>
## 9. 🛡️ <a name="h-09-what-a-production-system-needs-on-top"><img src="images/icons/heading/README/09-what-a-production-system-needs-on-top.svg" height="36" align="middle" alt="What a production system needs on top"></a>

The parts shown above are meant to be correct. These are missing on purpose, to keep the project small:

- **A login in front of the endpoints.** Here, anyone who knows an `appId` can replace its secret or read
  its current code. A real server never returns the current code, and shows the secret and the QR code
  only during enrollment.
- **A limit on attempts.** A window of three steps means three correct codes among a million, so without
  a limit a guess succeeds after a few hundred thousand tries. Count failures per account and lock or
  delay after a handful. `TotpVerifyRateLimiter` in `learning-utility` shows a simple version.
- **An encrypted secret.** Whoever copies `totp_seed` can create valid codes forever. The server needs the
  secret itself to compute codes, so it can't be hashed, only encrypted with a key kept outside the
  database. `TotpSecretCipher` in `learning-utility` does this with AES-256-GCM.
- **Hashed recovery codes.** The server only compares these, so it can store a hash, as with passwords.
- **A confirmation step.** Switch the second factor on only after the user has entered a first correct
  code. Otherwise a failed scan locks them out.

<!-- Library classes, linked to their source at the version this project uses. -->

[CodeGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/CodeGenerator.java
[CodeVerifier]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/CodeVerifier.java
[HashingAlgorithm]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/code/HashingAlgorithm.java
[QrDataFactory]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/qr/QrDataFactory.java
[QrGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/qr/QrGenerator.java
[RecoveryCodeGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/recovery/RecoveryCodeGenerator.java
[SecretGenerator]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/secret/SecretGenerator.java
[TimeProvider]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp/src/main/java/dev/samstevens/totp/time/TimeProvider.java
[TotpAutoConfiguration]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpAutoConfiguration.java
[TotpProperties]: https://github.com/samdjstevens/java-totp/blob/totp-1.7.1/totp-spring-boot-starter/src/main/java/dev/samstevens/totp/spring/autoconfigure/TotpProperties.java
