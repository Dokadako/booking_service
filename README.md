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
cp .env.example .env        # then set DB_PASSWORD, JWT_SECRET (openssl rand -base64 32), admin credentials
docker compose up --build
```
- API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui.html

## Tests
```bash
./mvnw verify
```
Integration tests start a real PostgreSQL with Testcontainers, so Docker must be running.

## API
| Method | Path | Access |
|---|---|---|
| POST | `/api/auth/register` | public |
| POST | `/api/auth/login` | public |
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

## Security notes
- Passwords hashed with BCrypt; login returns the same error for unknown email and wrong password.
- JWT signed with HS256; the key comes from `JWT_SECRET` and the app refuses to start with a key shorter than 256 bits.
- No credentials in code: the first admin is created from `ADMIN_EMAIL` / `ADMIN_PASSWORD`.
