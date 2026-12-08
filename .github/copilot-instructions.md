# Copilot instructions: Redhawk Student Scheduler

## Read before every change

- Read [docs/PROJECT-OVERVIEW.md](../docs/PROJECT-OVERVIEW.md) and [README.md](../README.md) for the product requirements and documented setup.
- Treat [src/main/java/edu/redhawk/RedhawkScheduler.java](../src/main/java/edu/redhawk/RedhawkScheduler.java) as the HTTP application and source of truth for the implemented routes.
- Keep this project's requirements in mind: students manage personal calendars, professors manage classes and assigned students, organizers manage club events, administrators manage university events and restore data, and maintainers manage accounts, customers, distributions, and updates.
- If a requirement is not explicit, ask before guessing. Do not silently invent behavior or change an acceptance criterion.

## Project and runtime

- Java 21-compatible Maven project. Package: `edu.redhawk`.
- Frontend: plain HTML/CSS/JavaScript in [src/main/resources/static/index.html](../src/main/resources/static/index.html). There is also a copy under [src/main/java/edu/redhawk/index.html](../src/main/java/edu/redhawk/index.html); the Maven-built frontend is the primary source under `src/main/resources`.
- Backend: Java 21, JDK `HttpServer`, Jackson, and SQLite JDBC. No web framework.
- Database: [src/main/java/edu/redhawk/Database.java](../src/main/java/edu/redhawk/Database.java) owns the schema and connections for `data/redhawk.db`.
- Run from the Maven project root:
  - Tests: `mvn test`
  - Build: `mvn package`
  - Server: `mvn exec:java`
- The server listens only on loopback and port `8080`. Start it with `mvn exec:java`, then open `http://localhost:8080`.
- Maven target output and `data/*.db*` are generated/local artifacts. Do not commit them or edit files under `target/`.
- Ask before adding a dependency or framework.

## Architecture and placement rules

- Route dispatch and HTTP/session handling stay in `RedhawkScheduler.handle()` and `RedhawkScheduler.authed()`.
- Keep domain/business rules in service classes (for example `AdminService` or `MaintainerService`) when they can be unit tested. Do not put the same rule only in JavaScript or in UI code.
- All `/api/*` endpoints must enforce authentication and authorization server-side. `RedhawkScheduler.current()` reloads active role/customer state on each request.
- Validate every API request independently of the browser form.
- Use `PasswordUtil.hash()` and `PasswordUtil.verify()` for password hashing and verification. Do not add plaintext passwords or create another hash format.
- Use `Database.getConnection()` and parameterized SQL (`PreparedStatement`) for database access.
- Preserve role checks and case-insensitive/customer-active checks. Do not weaken account, customer, or role restrictions.
- Use SQLite transactions and rollback for multi-step writes.
- Keep user-facing errors in clear JSON `{"error":"..."}` responses. Do not return a success response after a failed write.
- Preserve the existing same-origin API pattern and JSON shapes when adding routes or fields.

## Implemented behavior to preserve

- `POST /api/settings` accepts `{tz, remind}` and saves valid time zones and reminder lead times.
- Reminder lead time is limited to `0` through `10,080` minutes (7 days). Invalid, fractional, and nonnumeric API values must be rejected with an allowed-range message, and must leave the stored settings unchanged.
- Preset reminder values (`0`, `5`, `15`, `30`, `60`, `1440`) remain supported.
- After 5 consecutive failed sign-ins, the username is locked for 60 seconds.
- A lockout applies to further attempts for that username, including correct passwords.
- Four failures followed by a correct password permit sign-in and reset the failure state.
- Failed attempts must be tracked for missing usernames too, without revealing whether a username exists.
- The sign-in response must not expose whether a username or customer exists; retain a non-disclosing error for invalid credentials/access.
- NFR-1: requests should finish within 4,000 ms. `handle()` logs a warning for slower requests; preserve timing and do not introduce intentionally slow paths.
- Account/customer disabling takes effect on the next authenticated request.
- Event times are stored by the owner's wall-clock time and UTC instant rules; timezone changes must preserve event instants.

## UI requirements

- Use semantic HTML and existing accessible patterns: labels, dialogs, visible focus, and `role="alert"` for errors.
- Preserve the dark calendar layout and existing controls unless the request intentionally changes the UI.
- The Settings dialog currently exposes preset reminder values. If implementing custom reminder support, keep the presets and add a working custom minutes field.
- Custom reminders must be integers from `0` through `10,080`. Reject negative values, fractions, text, and values above 10,080 in both JavaScript and `/api/settings`.
- When reopening Settings after saving `30`, `30` must be shown rather than silently resetting or choosing a preset.
- Keep API calls same-origin and use the existing `api()` error-handling path.

## Testing conventions

- Use JUnit 5 and Mockito where mocking is useful. Keep tests small and isolated.
- Run `mvn test` after Java or API changes. Run `mvn package` when build output or packaging could be affected.
- Add or update focused tests for behavior that is introduced or corrected; do not add tests that only restate constants or trivial accessors.
- Test server/API validation as well as service logic. UI-only validation is not sufficient.
- Name acceptance-test methods with their AC-ID when implementing acceptance criteria, for example `AC_R1_customReminderDisplaysAfterReload`.
- Use Arrange / Act / Assert structure and comments for acceptance and boundary tests.
- Cover both success and failure boundaries, including `-1`, `10080`, `10081`, `2.5`, text, nonexisting users, inactive customers, and lockout expiration where relevant.
- Existing tests use `TCxx` names for unit cases and a shared local SQLite database. Isolate or clean new test data without deleting real `data/redhawk.db`.
- Never use demo passwords or real credentials in assertions or committed fixtures.

## Change workflow

- Make the smallest complete change that preserves existing behavior.
- Before editing, find the route, service, schema, frontend control, and existing test that cover the change.
- Update directly related documentation and tests with behavior changes.
- Do not regenerate or hand-edit `target/`, database files, distribution output, or backup files.
- Do not alter `data/redhawk.db` or files under `data/backups/` as part of normal source changes.
- For ambiguous requirements, use the ask-the-user tool rather than choosing a guess.
