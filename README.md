# TaskFlow

[![CI](https://github.com/hoanghuyho2k/TaskFlow/actions/workflows/ci.yml/badge.svg)](https://github.com/hoanghuyho2k/TaskFlow/actions/workflows/ci.yml)

A production-style project and task management application: a Java 21 / Spring Boot
REST API with PostgreSQL, JWT authentication with rotating refresh tokens,
per-user data isolation, and a responsive web UI. It has 119 automated tests that
run against a real PostgreSQL database through Testcontainers, CI on GitHub Actions,
and Docker-based deployment.

**[Live demo](https://taskflow-8ryh.onrender.com)** · [Swagger UI](https://taskflow-8ryh.onrender.com/swagger-ui/index.html)
(free hosting: the first request after idle can take up to a minute while the server wakes up)

**Stack:** Java 21, Spring Boot 4, Spring Security (OAuth2 resource server / JWT),
Spring Data JPA / Hibernate, PostgreSQL 17, Flyway, Springdoc OpenAPI, JUnit 5,
MockMvc, Testcontainers, Docker, GitHub Actions, Render + Neon.

## Engineering highlights

| Problem | Approach |
| --- | --- |
| Users must only see their own data | Every Project/Task query is scoped by owner ID in the repository layer. Another user's resources return **404**, not 403, so their existence is not leaked. |
| Two people editing the same task silently overwrite each other | **Optimistic locking** with a JPA `@Version` column. Clients send the version they read; a stale write gets **409 Conflict** with the current version. A test runs two real transactions to prove the lost update is rejected. |
| Short-lived access tokens log users out mid-session | **Rotating refresh tokens**: opaque 256-bit values, stored only as SHA-256 hashes. Each refresh revokes the old token. **Reuse detection**: replaying a rotated token revokes the whole login session. A row lock (`SELECT ... FOR UPDATE`) makes concurrent refreshes safe, and a multi-threaded test proves only one succeeds. |
| Password guessing against public endpoints | Per-IP **token-bucket rate limiting** on `/api/auth/**`, returning 429 + `Retry-After`. The limiter is unit-tested with a controllable clock. |
| Login reveals which emails are registered | Unknown emails still run a dummy bcrypt comparison, and both cases return the same error. |
| Schema drift between code and database | Versioned **Flyway** migrations own the schema; Hibernate runs with `ddl-auto=validate` and refuses to start on a mismatch. Integrity rules (not-blank, foreign keys, uniqueness) are also enforced by PostgreSQL constraints. |
| Tests that pass locally but fail elsewhere | Integration tests start a disposable **PostgreSQL 17 container** (Testcontainers `@ServiceConnection`). No shared database, no H2 differences. |
| Consistent, machine-readable errors | RFC 9457 **Problem Details** for validation, 401/404/409/429 responses, with per-field errors. |

## Architecture

```mermaid
flowchart LR
    Client[Web UI / API client] --> RL[Rate limit filter]
    RL --> Security[Spring Security: JWT bearer auth]
    Security --> Controller[REST controllers + validated DTOs]
    Controller --> Service[Transactional services: ownership, locking, token rotation]
    Service --> Repository[Spring Data JPA repositories]
    Repository --> PostgreSQL[(PostgreSQL)]
    Flyway[Flyway migrations V1-V6] --> PostgreSQL
```

Controllers handle HTTP; services own transaction boundaries, authorization and
DTO mapping; repositories handle persistence. Task-to-Project relationships are lazy.
Deleting a Project cascades to its Tasks; deleting a Task preserves its Project.

JWTs contain User ID, issuer, audience, and timestamps and are signed with HS256
(signed, not encrypted). Passwords and hashes are never token claims. See
[authentication](docs/authentication.md) for the full token lifecycle.

## Run locally

Prerequisites: Java 21, Docker with Compose, and OpenSSL for local signing-key
creation. Maven is downloaded by the wrapper; no separate Maven install is needed.

```sh
git clone https://github.com/hoanghuyho2k/TaskFlow.git
cd TaskFlow
docker compose up -d --wait postgres
export JWT_SECRET="$(openssl rand -base64 32)"
./mvnw spring-boot:run
```

Keep `JWT_SECRET` private. It must encode at least 32 random bytes. Keep it stable
across restarts if existing tokens should remain valid; changing it invalidates them.
There is no runtime signing-key default. Never use the committed test-only key for
a running deployment. Do not activate the `test` profile outside automated tests.

Compose runs PostgreSQL; Java runs on the host. PostgreSQL binds only to
`127.0.0.1:5432` and uses a named volume. `taskflow` / `taskflow_local` are public,
non-sensitive local development credentials, not production secrets. Export
`DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` to override the application connection.
Spring does not automatically load `.env` files. Compose initialization credentials
apply only to an empty volume; changing them does not change existing passwords.

In another terminal:

```sh
curl -i http://localhost:8080/actuator/health
```

Expect 200 with `status: UP`. Stop Java with Ctrl+C. Stop PostgreSQL with
`docker compose down`; adding `-v` intentionally deletes its data.

### Run the containerized app

```sh
export JWT_SECRET="$(openssl rand -base64 32)"
docker compose --profile demo up --build -d
```

Open http://localhost:8080. The demo profile uses the local Compose database
credentials described above. For a hosted deployment, configure `DB_URL`,
`DB_USERNAME`, `DB_PASSWORD`, and a stable Base64 `JWT_SECRET` in the host’s
secret manager; use a managed PostgreSQL service and enable HTTPS at the host.
The app container listens on port 8080 and runs as a non-root user.

The GitHub Actions workflow is configured to run `./mvnw verify` and build the
Docker image on pushes to `main` and on pull requests.

### Deploy the free demo

1. Create a PostgreSQL project on [Neon](https://neon.com/) and copy its direct
   connection details. Select a region near Render's Singapore region if
   available.
2. In Render, create a Blueprint from this repository and select `render.yaml`.
   Render creates the free Docker web service and generates a stable `JWT_SECRET`.
3. In the Render service's Environment settings, set `DB_URL` to the Neon
   connection URL, changing its scheme from `postgresql://` to
   `jdbc:postgresql://` and retaining `?sslmode=require`. Set `DB_USERNAME` and
   `DB_PASSWORD` from the same Neon connection details. Do not commit these
   values to GitHub.
4. Save the environment values and redeploy. Flyway applies the schema
   migrations on startup. Wait for `/actuator/health` to report `UP`, then open
   the service's `onrender.com` URL and register a demo account.

The Render Blueprint includes the public health check, free plan, and service
region. The Render free filesystem is temporary, so all persistent application
data must stay in Neon. Render's free web service may sleep and cold-start; Neon
also enforces free-plan usage limits. Check the providers' current limits before
sharing the demo widely.

## Explore the API

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- OpenAPI JSON: http://localhost:8080/v3/api-docs

Register a local example account (choose a different email if it already exists):

```sh
curl -i -X POST http://localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"learner@example.com","displayName":"Learner","password":"Example-password-123!"}'
curl -s -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"learner@example.com","password":"Example-password-123!"}'
```

Copy only the `accessToken` value into Swagger UI's **Authorize** dialog, without
quotes or JSON field names. Swagger adds `Bearer`. For curl, use
`-H 'Authorization: Bearer YOUR_ACCESS_TOKEN'` on Project and Task requests.
These example account credentials are documentation examples, not deployed credentials.

| Method | Path | Behavior |
| --- | --- | --- |
| POST | `/api/auth/register` | Register; 201, invalid fields 400, duplicate email 409 |
| POST | `/api/auth/login` | Access + refresh token; invalid credentials 401 |
| POST | `/api/auth/refresh` | Rotate refresh token, new access token; invalid/expired/revoked 401 |
| POST | `/api/auth/logout` | Revoke the login's refresh tokens; 204 |
| GET | `/api/dashboard` | Caller's Projects with their Tasks (used by the web UI) |
| GET / POST | `/api/projects` | Paginated listing / creation |
| GET / PUT / DELETE | `/api/projects/{id}` | Retrieve / replace details / delete Project and Tasks |
| GET / POST | `/api/projects/{projectId}/tasks` | Filtered paginated listing / creation |
| GET / PUT / DELETE | `/api/tasks/{id}` | Retrieve / replace details and priority / delete |
| PATCH | `/api/tasks/{id}/status` | Change status; stale `version` 409 |

Use actual IDs returned by the API. Project IDs and Task IDs are separate.
POST creates a new resource on each successful request. Creation returns 201,
deletion 204, and other successful domain operations 200. Missing resources return
404 (including another User's resources); invalid requests 400; missing/invalid
bearer authentication 401; a stale Task `version` 409; too many auth requests 429.

Pages start at zero; size defaults to 20 and is limited to 100. Task listing accepts
`status` and `priority`, combined with AND before pagination. Statuses are `TODO`,
`IN_PROGRESS`, `DONE`; priorities are `LOW`, `MEDIUM`, `HIGH`. New Tasks default to
TODO/MEDIUM. All status transitions, including reopening, are allowed.
PUT clears an omitted description; Task PUT requires title and priority and preserves
status. Task PUT and PATCH accept an optional `version` (from the last response);
if the Task changed since, the request fails with 409 and `currentVersion`.
Swagger requests mutate the real local database.

Further explanations: [registration](docs/registration.md) and
[JWT authentication](docs/authentication.md).

## Tests

Docker must be running (Testcontainers starts PostgreSQL automatically):

```sh
./mvnw verify
```

The 119 tests cover persistence and database constraints, CRUD, validation,
filtering and pagination, ownership isolation between users, optimistic locking
(including a real two-transaction race), registration and password rules, login,
refresh-token rotation, reuse detection, logout and concurrent refresh,
invalid/tampered/expired JWTs, rate limiting, and OpenAPI output. Most tests roll back
their writes; tests that need committed transactions clean up after themselves.
CI runs the same command on every push and pull request, then builds the Docker image.

## Project structure

```text
src/main/java/com/huyho/taskflow/
  auth/       Registration, login, refresh-token rotation, DTOs, password validation
  common/     Central Problem Details exception handling
  config/     Security, JWT, password encoding, OpenAPI
  project/    Project entity, repository, service, controller, dashboard
  ratelimit/  Token-bucket limiter and auth rate-limit filter
  task/       Task entity, enums, repository, service, controllers, DTOs
  user/       User entity and repository
src/main/resources/
  db/migration/  Versioned Flyway SQL migrations (V1-V6)
  static/        Web UI (HTML, CSS, vanilla JavaScript)
src/test/        API, security, concurrency and persistence tests
Dockerfile       Multi-stage build, non-root runtime image
compose.yaml     Local PostgreSQL and containerised demo profile
render.yaml      Render blueprint for the hosted demo
docs/            Registration and authentication guides
```

## Roadmap

- Project membership and Task assignment (shared projects with roles).
- Move rate-limit buckets and a token denylist to Redis for multi-instance deployments.
- Activity feed and notifications via domain events (outbox pattern, then Kafka).
- Structured JSON logging, Micrometer metrics, and distributed tracing.
- Refresh token in an HttpOnly cookie (with CSRF protection) instead of `localStorage`.

## Troubleshooting

- Port 8080 occupied: stop the old server before restarting, or use `SERVER_PORT=8081`.
- Missing/invalid `JWT_SECRET`: export a Base64-encoded random key before startup.
- 401 in Swagger: paste only a fresh token and reauthorize after changing the signing key.
- 404: verify the resource exists and use a Task ID for Task routes, not a Project ID.
- Database connection failure: check `docker compose ps` and `docker compose logs postgres`.
- Migration checksum mismatch: restore the applied migration and add a new version.
- Schema mismatch: compare mappings and migration SQL; do not hide it with `ddl-auto=update`.
