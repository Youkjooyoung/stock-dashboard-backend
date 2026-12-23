# Codex Guide - Backend

## Language
- Write every reply, plan, question, progress report and final summary to the user in Korean (합니다체, decided 2026-12-08). This holds even when the instructions, logs or tool output you just read are in English. Keep code, commands, file paths, identifiers and original error messages as they are.

## Project
- Spring Boot 4.1.3 (Spring Framework 7) backend for the stock dashboard.
- Java 21, Maven, MyBatis, MySQL, WebSocket/STOMP, JWT, OAuth (Kakao, Google, Naver), PortOne, Resend, AWS S3, Claude API (Anthropic Java SDK), Sentry (error alerts).
- Main package: `com.stock.dashboard`.

## Local Commands
- Run tests: `./mvnw test`
- Run app: `./mvnw spring-boot:run`
- Build package: `./mvnw clean package`

## Configuration
- Keep real credentials out of tracked files.
- Use `src/main/resources/application.properties.example` as the environment variable checklist.
- Local `application.properties` may exist for development, but all secrets must come from environment variables.
- AI analysis uses the Claude API through the official Anthropic Java SDK (`anthropic-java`) with `ANTHROPIC_API_KEY` and optional `ANTHROPIC_MODEL` (default `claude-opus-5-5`). The SDK owns its HTTP client, timeout and retries; the shared `HttpClient` rule below is for raw HTTP calls.

## Content And Automation APIs
- Notices: anyone reads `GET /api/notices` (public, no login); admins write `POST/PUT/DELETE /api/admin/notices`. Automation (RPA) posts with an admin credential and `source: "SYSTEM"`. Admins may send `multipart/form-data` instead (fields + up to 3 `images`; on PUT, `keepImageIds` lists the images to keep). Admin notice bodies are HTML from the frontend Tiptap editor (2026-12-08); `CONTENT_MAX` is 20000 because tags count toward the length (about 5000 visible characters plus formatting). The frontend renders only an allowlist of tags without attributes, so the server stores the HTML as is; RPA notices stay plain text.
- 1:1 inquiries: users `POST/GET /api/inquiries` (own only, 5 per hour); admins `GET /api/admin/inquiries`, `POST /api/admin/inquiries/{id}/answer`. `category` is one of ACCOUNT, MARKET, AI, PORTFOLIO, BUG, ETC (admin list filters with `?category=`). Question, answer and notice images go through `AttachmentService`: up to 3, 5 MB each, PNG/JPG/GIF/WEBP checked by file signature, stored private in S3 and returned as 1-hour presigned URLs. JSON requests keep working; multipart requests carry images. `AccountPurgeService` deletes a user's inquiries and their image files.
- AI: `GET /api/ai/usage` (used/limit in the last hour); `GET/PUT /api/user/invest-style` (SHORT/LONG/STABLE) is appended to the Claude system prompt.
- Signals: `GET /api/stock/signals` (public) lists today's signals from stored daily prices (52-week high/low, volume surge, 5-day streaks, 20/60-day MA cross; top 20 each, thresholds in `SignalService`). Cached as `signals` and cleared with `latestPrices` after each collection. Real-time quotes were rejected on 2026-12-14: the KIS Open API terms (Article 5③) forbid giving quotes to third parties.
- Collection monitor (RPA hook): `GET /api/admin/collect/gaps?days=30` flags weekdays with 0 rows or under 90% of the busiest day; re-collect a day with `POST /api/stock/collect?basDt=`.
- Operations RPA (2026-12-23): `ops/rpa/daily_check.py`, run by the `RPA Daily Check` workflow Mon-Sat 12:30 KST with the admin account in the secrets `RPA_ADMIN_EMAIL`/`RPA_ADMIN_PASSWORD`. It re-collects missing days and posts a `SYSTEM` notice only when a day was recovered or is still failing (failure also fails the workflow); a day that stays at 0 rows after a successful request is treated as a market holiday and gets no notice. It never posts the same title twice. Its daily login replaces the admin's refresh token, so a browser session of that admin must log in again after 12:30.

## Coding Rules
- Use constructor injection with `@RequiredArgsConstructor` and `private final` dependencies.
- Controllers should return `ResponseEntity<T>` and keep business logic in services.
- Prefer request/response DTOs for new APIs instead of raw maps when the shape is stable.
- MyBatis mapper SQL must keep soft-delete and ownership filters explicit.
- Do not log tokens, API keys, passwords, OAuth secrets, identity verification data, or payment secrets.

## Security Rules
These rules come from the 2026-10-15 security review. Each one closes a problem that was reproduced on a running server.
- JWT: every token signed with the access key carries a `typ` claim (`access`, `verify`, `social_signup`). Validate the type; never accept one kind of token in place of another. Add a `JwtUtilTest` case for every new token type.
- WebSocket/STOMP: every inbound frame passes `StompAuthChannelInterceptor`. Register each new subscription destination there explicitly. Clients may SEND only to `/app/**`.
- Personal data goes to `/user/queue/**` through `convertAndSendToUser(email, ...)`, never to a `/topic/**` destination keyed by a user ID.
- Shared or broadcast responses (chat, rankings) must not contain email addresses or other personal data. Expose a public ID such as `senderId` and mark internal fields with `@JsonIgnore`.
- Never put access or refresh tokens in URLs (query, fragment, OAuth `state`). Social account linking uses `OAuthLinkStateStore` with POST `/api/auth/link/{provider}/start` and `/api/auth/link/callback`.
- Trust a social provider's email only when the provider marks it verified (Kakao `is_email_verified`, Google `verified_email`). Naver has no verified flag: trust only an `@naver.com` address (the Naver account's own mailbox) and use the replacement `naver_<id>@naver.com` for any other email (decided 2026-12-08). Social login must apply the same lock and soft-delete checks as password login.
- A first-time social user gets no account at login: `/api/auth/{provider}/exchange` returns `signupRequired` with a 10-minute `social_signup` token (response body only, never a URL). `POST /api/auth/social/signup` (permitAll) creates the user only after PortOne verification passes the under-14 check (403), so no personal data of a child is stored.
- Identity verification (PortOne) must check `code == 0` and `certified == true`. Never treat two empty values as a match, and store the certified name/phone instead of user-submitted values.
- User-facing errors throw `BusinessException` with an HTTP status. `GlobalExceptionHandler` hides every other exception behind a fixed message; never return `e.getMessage()` from library or database exceptions.
- Every error response carries `{"message": "..."}` in 합니다체 (decided 2026-12-06 for the whole site: every user-facing text, mail and AI answer ends in -다/-까, never -요; the frontend uses the same style). No login or an invalid/expired token is 401 (expired: "로그인이 만료되었습니다…"), a missing role is 403; the frontend refreshes the token on 401. Errors outside controllers (404, 405, 413, 415, filter errors) get the same `message` through `ErrorMessageConfig`; status texts live in `GlobalExceptionHandler.messageFor`. Failures of external services (PortOne, Resend, Kakao/Google, S3, public data API) become `BusinessException` 502 with the cause logged by class name only. Rejected chat sends answer on `/user/queue/errors`.
- External HTTP calls use the shared `HttpClient` bean with `HttpClientConfig.REQUEST_TIMEOUT`. Check the status code of every external response.
- Endpoints that cost money or send messages (AI, email) need a per-user limit; see `AiUsageLimiter`.
- Validate input with allow-list patterns. Do not add keyword blacklists; SQL injection is prevented by MyBatis `#{}`. Never use `${}` in mappers.
- Every public `permitAll` endpoint must be used by the frontend or documented; delete unused endpoints instead of leaving them open.
- `@Scheduled` jobs run on the dedicated `taskScheduler` (`SchedulingConfig`), not on the WebSocket broker scheduler.
- Test property files contain dummy values only.
- Every security fix ships with a regression test.

## Database Migrations
- Schema changes go only into `src/main/resources/db/migration/V<n>__<description>.sql` (Flyway). Never edit a migration that is already applied; add a new version instead.
- Migrations must work on an empty MySQL 8 database (CI integration tests build the schema with Flyway) and on production. All tables and columns are UPPER_SNAKE since V7 (`USERS`, `PORTFOLIO`). Schema rules, FK delete policy and ERD: `docs/DB_SCHEMA.md`.
- The application connects as a least-privilege user (`DB_USERNAME`); Flyway uses `FLYWAY_USER` with DDL rights on `stock_dashboard` only.
- Production keeps `spring.flyway.enabled` off unless `FLYWAY_ENABLED=true` is set on the server.
- Do not collect resident registration numbers (Personal Information Protection Act, Article 24-2). Identity comes from the PortOne certification result only.

## Operations State (2026-10-15)
- The API host runs nginx 1.24 (Let's Encrypt TLS, 80 -> 443) in front of Spring on `localhost:8443`; nginx forwards `X-Real-IP` and `X-Forwarded-For`. Auth endpoints are rate limited in nginx (`/etc/nginx/conf.d/ratelimit.conf`, zone `auth_limit`).
- Applied manually in production on 2026-10-15: the unique social provider email key and the resident number drop (scripts removed from `sql/` on 2026-12-02; see git history).
- 2026-12-06: production MySQL runs in UTC, so `DB_URL` uses `serverTimezone=UTC` (set in `/etc/stock-dashboard.env`). With `Asia/Seoul` the app read every DB-side `NOW()` value 9 hours early: login lockout released at once, refresh-token grace never applied, displayed times were off. `serverTimezone` must always match the MySQL server time zone; the JVM keeps `TZ=Asia/Seoul`. Regression test: `DbTimeZoneIntegrationTest`.
- 2026-12-06: daily DB backup (`ops/install-db-backup.sh`: mysqldump 04:00 KST, 7 days on the EC2) plus daily EBS snapshots outside the server; restore drill `sudo stock-db-restore-drill`. Uptime is watched from outside on `/actuator/health` (UptimeRobot, mail). Every `log.error` becomes a Sentry issue when `SENTRY_DSN` is set (prod only, `send-default-pii=false`, INFO logs are not attached); keep personal data out of WARN/ERROR log lines. See `docs/DB_SCHEMA.md`.
- Login lockout is time based (`USERS.LOCKED_UNTIL`, 15 minutes). Accounts locked without `LOCKED_UNTIL` still need an admin unlock.
- PortOne certifications are single use (`CERTIFICATION_USE`). Social users get their certified name/phone registered on first identity verification.
- Before Flyway, schema changes were applied by hand (covered by V1/V2; the old scripts were removed from `sql/` on 2026-12-02). Flyway is enabled in production since 2026-10-15 (`FLYWAY_USER=stock_migrator`); V1 is a baseline, V2 added query indexes, V3 drops the unused upper-case `PORTFOLIO` table only when it exists under that exact name and is empty. V7-V11 (2026-12-01) are the schema refactor: naming, normalization (ITEM_ID/USER_ID instead of copied ticker/name/email), FK delete rules, CHECK constraints, hashed mail-link tokens (`USER_TOKEN`), STOCK_PRICE unique key (applied by hand first in production; see `docs/DB_SCHEMA.md`).
- On case-insensitive databases (Windows, macOS) `PORTFOLIO` and `portfolio` are the same table. Never drop or rename by name alone; check `BINARY table_name` first.

## Deployment Notes
- Production runs on AWS and is deployed through GitHub Actions after push to `main`.
- `main` is protected (PR required, `Test & Package (JDK 21)` must pass, admins included). Never commit or push to `main` directly.
- Branches are only `main`, `dev` (features, refactors), `fix` (bugs) and `docs` (documents). Do not create other branches. After a PR is merged, reset `dev`, `fix` and `docs` to `main`.
- After completing backend work, push the branch and merge it through a PR, then verify the Backend Auto Deploy workflow result.
- Before deployment, verify required environment variables are set on the server.
- Rotate any credential that was previously committed or shared in plain text.

## Latest Verified State
- Date: 2026-12-01
- Spring Boot 4.1.3 with no deprecated API warnings (PR #33); unit tests pass and the Backend Auto Deploy succeeded.
- Required final checks before handoff: `./mvnw test`, `./mvnw clean package -DskipTests`, GitHub Actions deploy success.
