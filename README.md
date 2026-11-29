# Booking Service

REST API for booking meeting rooms: users register, browse rooms and book time slots;
administrators manage rooms. The focus is correctness under concurrent requests
(no double booking), security and test coverage.

> Status: in progress. Auth, room management, bookings and double-booking prevention are done; cancellation is next (see [docs/TASKS.md](docs/TASKS.md)).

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
| POST, PUT, DELETE | `/api/rooms`, `/api/rooms/{id}` | ADMIN |
| POST | `/api/bookings` | authenticated |
| GET | `/api/bookings/my` | authenticated (own bookings only) |

Booking rules: starts in the future but at most 90 days ahead, both ends on a 15-minute boundary, lasts from 15 minutes to 8 hours.
`GET /api/bookings/my` can be sorted by `startsAt`, `endsAt`, `createdAt`, `status`, `roomName`, e.g. `?sort=roomName,asc`.
Times are ISO-8601 instants in UTC, e.g. `2026-11-02T09:00:00Z`.

## Design decision: no double booking

Two confirmed bookings of the same room must never overlap, even when requests arrive at the same moment.
The solution has two parts: the database guarantees it, and a row lock keeps concurrent requests from deadlocking.

| Option | Result in a race of 10 simultaneous requests for one slot |
|---|---|
| Check for overlaps in Java, then insert | **Broken:** all requests see a free slot and insert; 4–5 bookings for one hour. |
| PostgreSQL exclusion constraint alone | Always one booking, but inserts waiting on each other deadlock: 54 of 3,000 requests got a 500. |
| Constraint + retry the aborted transaction | Worse: retried losers deadlock again; 135 of 3,000 failed after 3 attempts. |
| **Constraint + lock the room row** (chosen) | 300 rounds: exactly one booking each, every other request a clean 409, no deadlocks. |

```sql
EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
WHERE (status = 'CONFIRMED')
```
- **The constraint** is the guarantee: PostgreSQL rejects an overlapping row from any writer, including future
  code or a manual SQL fix. `'[)'` makes 10:00–11:00 and 11:00–12:00 compatible; cancelled bookings never block.
  The service turns its error `23P01` into `409 Conflict`.
- **The lock** (`SELECT ... FOR UPDATE` on the room) makes bookings of one room run one after another, so a
  request never waits on another uncommitted insert. Bookings of different rooms do not wait for each other.
- **The cost:** PostgreSQL-specific (`btree_gist` extension), and one room accepts bookings one at a time,
  which is fine for transactions this short.

`BookingOverlapIntegrationTest` covers every way two ranges can overlap and the 10-request race.

## Security notes
- Passwords hashed with BCrypt; login returns the same error for unknown email and wrong password.
- JWT signed with HS256; the key comes from `JWT_SECRET` and the app refuses to start with a key shorter than 256 bits.
- No credentials in code: the first admin is created from `ADMIN_EMAIL` / `ADMIN_PASSWORD`.
