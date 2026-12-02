# Booking Service

REST API for booking meeting rooms: users register, browse rooms and book time slots;
administrators manage rooms. The focus is correctness under concurrent requests
(no double booking), security and test coverage.

> Status: in progress. Auth, room management, bookings, double-booking prevention and cancellation are done; availability search is next (see [docs/TASKS.md](docs/TASKS.md)).

## Stack
Java 21 · Spring Boot 4 · Spring Security (JWT, OAuth2 resource server) · Spring Data JPA / Hibernate ·
PostgreSQL · Flyway · JUnit 5, Mockito, Testcontainers · Docker Compose · GitHub Actions · OpenAPI

## Architecture
```
controller  →  service (@Transactional, business rules)  →  repository (Spring Data JPA)  →  PostgreSQL
   DTOs (records)        entities never leave the service layer         schema via Flyway migrations
```
Code is organised by feature (`auth`, `user`, `room`, `booking`), not by layer. Errors are returned as
RFC 9457 problem details from a single `GlobalExceptionHandler`.

## Run locally
```bash
cp .env.example .env        # then fill in every value; JWT_SECRET: openssl rand -base64 32
docker compose up --build
```
- API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui.html (enabled by `compose.yaml` for local development only)
- Emails sent by the app (password reset): http://localhost:8025 (Mailpit, local development only)
- PostgreSQL from this machine: `localhost:5432` (role `booking`). If compose reports *port 5432 is already
  allocated / address already in use*, another PostgreSQL is running there: stop it, or set `DB_HOST_PORT=5433`
  in `.env`.

The database is created on the first start of an empty volume. A volume created by an older `compose.yaml`
runs the app as a superuser, so the database now stays *unhealthy* on it (and the app logs a warning if it
ever connects as a superuser). Recreate it with `docker compose down -v` — this **deletes all local data**.

## Tests
```bash
./mvnw verify
```
Integration tests start a real PostgreSQL with Testcontainers, so Docker must be running.

## API
| Method | Path | Access |
|---|---|---|
| POST | `/api/auth/register` | public |
| POST | `/api/auth/login` | public; `429` after 5 failed attempts from the same IP address |
| POST | `/api/auth/password-reset` | public; always `202`, emails a link if the account exists |
| POST | `/api/auth/password-reset/confirm` | public; token from the link + new password |
| GET | `/api/rooms`, `/api/rooms/{id}` | authenticated |
| POST, PUT | `/api/rooms`, `/api/rooms/{id}` | ADMIN |
| DELETE | `/api/rooms/{id}` — deactivates the room; `409` with `bookingIds` while bookings that have not started remain | ADMIN |
| POST | `/api/bookings` | authenticated |
| GET | `/api/bookings/my` | authenticated (own bookings only) |
| DELETE | `/api/bookings/{id}` — cancels; `409` once it has started | owner or ADMIN; others get `404` |

A deactivated room disappears from the API (repeating DELETE answers `404`) but its past bookings keep it in
their history; a meeting already in progress ends normally. A cancelled booking stays visible in `/my`.

Booking rules: starts in the future but at most 90 days ahead, both ends on a 15-minute boundary, lasts from 15 minutes to 8 hours.
`GET /api/bookings/my` can be sorted by `startsAt`, `endsAt`, `createdAt`, `status`, `roomName`, e.g. `?sort=roomName,asc`.
Times are ISO-8601 instants in UTC, e.g. `2026-11-02T09:00:00Z`.

## Design decision: no double booking

Two confirmed bookings of the same room must never overlap, even when requests arrive at the same moment.
The database guarantees it; a row lock makes concurrent requests queue instead of deadlocking.

| Option | Result in a race of 10 simultaneous requests for one slot |
|---|---|
| Check for overlaps in Java, then insert | **Broken:** all requests see a free slot and insert; 4–5 bookings for one hour. |
| `SERIALIZABLE` transactions | Correct, but conflicting transactions fail and every write needs retry logic; retries proved fragile here (next rows). |
| PostgreSQL exclusion constraint alone | Always one booking, but inserts waiting on each other deadlock: 54 of 3,000 requests got a 500. |
| Constraint + retry the aborted transaction | Worse: retried losers deadlock again; 135 of 3,000 failed after 3 attempts. |
| **Constraint + lock the room row** (chosen) | 300 rounds: exactly one booking each, every other request a clean 409, no deadlocks. |

How it works when a booking is created:
1. **Lock the room** (`PESSIMISTIC_WRITE`; Hibernate issues `SELECT ... FOR NO KEY UPDATE` on PostgreSQL).
   Two such locks on one row conflict, so bookings of one room run one after another.
2. **Check for an overlap** under the lock and answer `409 Conflict`. This is the normal path.
   The check uses the constraint's own expression (`tstzrange(...) && tstzrange(...)`), so the constraint's
   index answers it from a few index pages, however long the room's booking history grows.
3. **Insert.** The exclusion constraint is the backstop: it rejects an overlap from any writer that skipped
   the lock, and the service turns its error `23P01` into `409` too.

```sql
EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
WHERE (status = 'CONFIRMED')
```
`'[)'` makes 10:00–11:00 and 11:00–12:00 compatible; cancelled bookings never block a slot.

Rules and costs:
- **Every code path that creates or re-confirms a booking, or changes a room (edit, deactivate), must lock the
  room first.** Without it, concurrent inserts can deadlock again (40P01), a booking can slip into a room being
  deactivated, and an edit can undo a deactivation (Hibernate writes every column, `active` included).
- Waiting for the lock is capped by `lock_timeout` (`DB_LOCK_TIMEOUT`, default 5 s), answered with `503`,
  so a stuck lock cannot hold pool connections forever. While requests wait, they do hold a connection.
- PostgreSQL-specific: needs the `btree_gist` extension and permission to create it.

`BookingOverlapIntegrationTest` covers every way two ranges can overlap and races 10 requests for 150 rounds.

## Login protection and password reset

- **Failed logins are counted per IP address**, never per account: guessing someone's password cannot lock
  them out. After 5 failures in a row from one address, every login from it is refused with `429` — even with
  the right password, and before BCrypt runs, so guessing also costs no CPU. A successful login resets the count.
- **The only way to unblock is a password reset**: `POST /api/auth/password-reset` emails a one-time link,
  valid for 10 minutes. Completing it changes the password and unblocks the address the reset was requested
  from. The answer is the same whether or not the email is registered, and the request is processed in the
  background after the answer, so its timing does not reveal it either. At most 3 emails per account and 10 per
  address per hour; parallel requests wait on PostgreSQL advisory locks, so they cannot exceed the caps.
- **Only a SHA-256 hash of the link's token is stored**; the token exists only in the email. A fast hash is
  enough because the token is 256 random bits, not a password a person chose.
- **Known limitation:** someone with a registered account can lift their own address's block by resetting
  their own password, then guess 5 more times. The email caps bound this (about 50 guesses per address per
  hour); restricting sign-up to verified university emails will make extra accounts hard to get.
- **Known trade-off:** users behind one shared address (a campus network, a dormitory) share the count, so one
  person's 5 wrong guesses block login for all of them until someone resets a password.
- Behind a reverse proxy, set `FORWARD_HEADERS_STRATEGY=framework` so the real client address is used. Without
  a proxy keep the default `none`, or clients could send a fake `X-Forwarded-For` and dodge the limit.
- Mail: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_SMTP_AUTH`, `MAIL_STARTTLS`, `MAIL_FROM`;
  `PASSWORD_RESET_URL` is the frontend page that receives `?token=...`. Until there is a frontend, copy the
  token from the email in Mailpit and call the confirm endpoint from Swagger.

## Security notes
- **Passwords:** BCrypt, at most 72 bytes (see `Passwords`: BCrypt would ignore the rest). Login gives the same
  error and takes the same time for an unknown email and a wrong password, so it does not reveal which emails
  are registered.
- **JWT:** HS256 with a key from `JWT_SECRET` (the app refuses to start with less than 256 bits). Only tokens
  with this service's issuer and an expiry are accepted; `JWT_TTL` is capped at 24 h because tokens cannot be
  revoked. Changing `JWT_SECRET` logs everyone out. Change it whenever the database is reset: user ids start
  from 1 again, so an old token would act as whichever new user gets its id.
- **Admin:** created from `ADMIN_EMAIL` / `ADMIN_PASSWORD` (both or neither; at least 12 characters) before
  the server accepts requests. Consequences of keeping the admin in environment variables:
  - changing `ADMIN_PASSWORD` and restarting changes the admin's password, but tokens already issued stay
    valid until they expire; after a leak, change `JWT_SECRET` too;
  - changing `ADMIN_EMAIL` creates a second admin and leaves the old one an admin (a warning is logged on
    every start until it is demoted in the database).
- **Database:** the app connects as a role that owns its database but is not a superuser; compose publishes
  PostgreSQL on `127.0.0.1` only.
- **API docs** are off unless `API_DOCS_ENABLED=true`.
- **Supply chain:** CI has read-only permissions; actions, Docker images and the Maven download are pinned by
  SHA/digest/checksum, and Dependabot proposes updates weekly.
- **Known gaps** (see [docs/TASKS.md](docs/TASKS.md)): registration reveals whether an email is taken; no
  per-user booking limits.
