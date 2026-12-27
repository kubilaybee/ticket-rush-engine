# ticket-rush-engine

[![CI](https://github.com/kubilaybee/ticket-rush-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/kubilaybee/ticket-rush-engine/actions/workflows/ci.yml)

A backend for flash-sale ticketing. It addresses four problems that appear when many people want the same seat at once:

| Problem | Approach |
|---|---|
| Concurrent requests oversell a seat | Three interchangeable PostgreSQL locking strategies, benchmarked against a naive version |
| Bots flood the booking endpoints | Atomic token bucket in Redis Lua that fails closed |
| A retried checkout charges twice | `Idempotency-Key` with a request fingerprint and response replay |
| A paid order never produces a ticket | Transactional outbox and a deduplicating Kafka consumer |

**Stack:** Java 21, Spring Boot 4.2, PostgreSQL 16 (Flyway), Redis 7 (Lua), Apache Kafka 3.8 (KRaft), Testcontainers 2.x.

## Architecture

```mermaid
flowchart TD
    client([Client])

    subgraph hold ["POST /api/v1/seats/{seatId}/hold"]
        rl1["@RateLimited<br/>token bucket"]
        guard["SeatHoldGuard<br/>SET NX with TTL"]
        strategy["SeatLockStrategy<br/>pessimistic, optimistic or conditional update"]
        rl1 --> guard --> strategy
    end

    subgraph checkout ["POST /api/v1/payments/checkout"]
        rl2["@RateLimited<br/>token bucket"]
        idem["@Idempotent aspect<br/>fingerprint, lock, replay"]
        pay["PaymentCheckoutService<br/>one transaction"]
        rl2 --> idem --> pay
    end

    subgraph async ["Ticket issuance"]
        relay["OutboxKafkaRelay<br/>FOR UPDATE SKIP LOCKED"]
        kafka{{"Kafka topic: ticket-issued"}}
        consumer["TicketIssuedConsumer"]
        relay --> kafka --> consumer
    end

    redis[("Redis")]
    seats[("PostgreSQL<br/>seats, reservations")]
    records[("PostgreSQL<br/>idempotency_records")]
    outbox[("PostgreSQL<br/>outbox_events")]
    processed[("PostgreSQL<br/>processed_events")]
    gateway["PaymentGateway<br/>simulated"]

    client --> rl1
    client --> rl2
    rl1 -.-> redis
    guard -.-> redis
    rl2 -.-> redis
    idem -.-> redis
    strategy --> seats
    idem --> records
    pay --> seats
    pay --> gateway
    pay --> outbox
    outbox --> relay
    consumer --> processed
```

A seat moves from `AVAILABLE` to `HELD` to `SOLD`. PostgreSQL alone decides every transition. Redis filters traffic in front of it, and Kafka carries the result after the commit.

## Concurrency benchmark

100 threads try to hold **one** seat at the same time, against a real PostgreSQL 16 container.

| Strategy | Threads | Success | Conflicts | Errors | Oversold | Total (ms) | p50 (ms) | p95 (ms) | p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `NAIVE (broken)` | 100 | 10 | 90 | 0 | **9** | 52.8 | 35.3 | 47.9 | 49.8 |
| `PESSIMISTIC` | 100 | 1 | 99 | 0 | **0** | 266.1 | 145.5 | 252.0 | 260.7 |
| `OPTIMISTIC` | 100 | 1 | 99 | 0 | **0** | 68.7 | 40.9 | 62.6 | 64.8 |
| `CONDITIONAL_UPDATE` | 100 | 1 | 99 | 0 | **0** | 108.4 | 60.7 | 101.9 | 103.9 |

These numbers come from a single local run after warm-up and will differ on other machines. The benchmark calls the service directly and bypasses the Redis guard, so all contention reaches PostgreSQL. The naive version exists only in the test sources, where a latch makes sure at least two requests read the seat before anyone writes.

**What the numbers show**

- **The connection pool shapes the latency.** HikariCP has 10 connections, so 90 of the 100 threads start by waiting for one. It also explains the 10 naive winners: every request in the first wave of 10 read `AVAILABLE` before any of them committed.
- **Optimistic had a lower p95 than conditional update because its losers do less work.** After the winner commits, an optimistic loser needs one `SELECT` to see that the seat is gone. A conditional-update loser needs two statements: the `UPDATE` that matches no row, and a query that tells `409` from `404`. With 99 losers sharing 10 connections, that difference adds up in the queue.
- **Pessimistic was slowest because every request queues for the same row lock**, including those that only find out the seat is taken.

Conditional update is still the default, because it needs the fewest statements when a hold succeeds. [ADR 002](docs/adr/002-seat-locking-strategies-and-benchmark.md) explains the choice.

To print the table for your machine, run `./mvnw verify` and look for the output of `ConcurrencyOversellingBenchmarkIT`.

## Failure modes and consistency

| Situation | Result | Verified by |
|---|---|---|
| Redis down on a rate-limited endpoint | `503 RATE_LIMITER_UNAVAILABLE`. Fails closed, because nothing else enforces the limit. | `RateLimitFailClosedIT` |
| Redis loses or evicts the key of a held seat | `409 SEAT_UNAVAILABLE`. PostgreSQL is the source of truth and rejects the second hold. | `SeatReservationIT` |
| Redis fails after the rate limit check of a hold | The guard is skipped and PostgreSQL decides. | By design, no dedicated test |
| 10 parallel checkouts with the same key | One `200` and nine `409 IDEMPOTENCY_CONFLICT` while the first is running. Later retries replay the stored `200`. One charge in total. | `PaymentIdempotencyIT` |
| Same key, altered payload | `422 IDEMPOTENCY_PAYLOAD_MISMATCH` | `PaymentIdempotencyIT` |
| Checkout after the hold has expired | `410 HOLD_EXPIRED`. No charge, and the key can be used again. | `PaymentIdempotencyIT` |
| Kafka down during checkout | `200`. The event stays `PENDING` and is relayed automatically once Kafka is back. | `OutboxRelayFaultToleranceIT` |
| Kafka delivers an event twice | The consumer finds the id in `processed_events` and skips it. | `OutboxRelayFaultToleranceIT` |
| Several relay instances run at once | `SKIP LOCKED` gives each one different rows. | `OutboxRelayFaultToleranceIT` |

## Quick start

Requires JDK 21 and Docker.

```bash
docker compose up -d
./mvnw spring-boot:run
```

On Windows, use `.\mvnw.cmd` instead of `./mvnw`. The application listens on `http://localhost:8080`, and Flyway creates the schema on startup. No configuration is needed. If port 5432 or 6379 is already in use, copy `.env.example` to `.env` and change `DB_PORT` or `REDIS_PORT`.

There is no endpoint for creating seats, so insert one:

```bash
docker compose exec postgres psql -U ticket_rush -d ticket_rush -c \
  "INSERT INTO seats (id, event_id, seat_no, status)
   VALUES ('11111111-1111-4111-8111-111111111111', gen_random_uuid(), 'A1', 'AVAILABLE')"
```

### Tests

```bash
./mvnw verify
```

This runs one context test and 35 integration tests against real PostgreSQL, Redis and Kafka containers. It needs Docker, but not the compose stack.

## API

The examples use the seat inserted above.

### Hold a seat

```bash
curl -i -X POST "http://localhost:8080/api/v1/seats/11111111-1111-4111-8111-111111111111/hold?strategy=OPTIMISTIC" \
  -H "X-User-Id: 22222222-2222-4222-8222-222222222222"
```

`strategy` is optional: `PESSIMISTIC`, `OPTIMISTIC` or `CONDITIONAL_UPDATE` (default). A hold lasts 10 minutes.

```http
HTTP/1.1 201
X-RateLimit-Remaining: 9
Content-Type: application/json

{
  "reservationId": "d512b3f5-4a42-4624-a11b-b98f90b37405",
  "seatId": "11111111-1111-4111-8111-111111111111",
  "userId": "22222222-2222-4222-8222-222222222222",
  "status": "ACTIVE",
  "expiresAt": "2026-12-27T22:23:27.152331Z",
  "strategy": "OPTIMISTIC"
}
```

### Check out

```bash
curl -i -X POST "http://localhost:8080/api/v1/payments/checkout" \
  -H "Content-Type: application/json" \
  -H "X-User-Id: 22222222-2222-4222-8222-222222222222" \
  -H "Idempotency-Key: order-1001" \
  -d '{"seatId": "11111111-1111-4111-8111-111111111111", "amount": 149.90, "currency": "EUR"}'
```

```http
HTTP/1.1 200
X-RateLimit-Remaining: 8
Content-Type: application/json

{
  "reservationId": "d512b3f5-4a42-4624-a11b-b98f90b37405",
  "seatId": "11111111-1111-4111-8111-111111111111",
  "userId": "22222222-2222-4222-8222-222222222222",
  "seatStatus": "SOLD",
  "paymentReference": "SIM-2cf425a1-61fc-35b9-8b5b-5aaac3ebb363",
  "amount": 149.90,
  "currency": "EUR",
  "confirmedAt": "2026-12-27T22:13:28.026542Z"
}
```

Sending the same request again returns the same body without a second charge.

### Errors

Errors follow RFC 7807 (`application/problem+json`), with a stable `errorCode` and a `timestamp`. Validation errors also contain an `errors` object with messages per field. Stack traces, SQL and class names are never returned.

```json
{
  "title": "Conflict",
  "status": 409,
  "detail": "The seat is already held or sold.",
  "errorCode": "SEAT_UNAVAILABLE",
  "timestamp": "2026-12-27T22:13:27.500933Z"
}
```

| Status | `errorCode` | Cause |
|---:|---|---|
| 400 | `VALIDATION_FAILED` | A body field is missing or invalid |
| 400 | `INVALID_IDEMPOTENCY_KEY` | `Idempotency-Key` is missing, blank or longer than 255 characters |
| 400 | `BAD_REQUEST` | `X-User-Id` is missing or not a UUID, or another parameter is malformed |
| 404 | `SEAT_NOT_FOUND` | The seat does not exist |
| 409 | `SEAT_UNAVAILABLE` | The seat is held by someone else or sold |
| 409 | `IDEMPOTENCY_CONFLICT` | A request with this key is still running |
| 410 | `HOLD_EXPIRED` | The hold ended before checkout |
| 422 | `IDEMPOTENCY_PAYLOAD_MISMATCH` | The key was used for a different request |
| 429 | `RATE_LIMIT_EXCEEDED` | No tokens left; `Retry-After` gives the wait in seconds |
| 500 | `INTERNAL_ERROR` | Unexpected failure |
| 503 | `RATE_LIMITER_UNAVAILABLE` | Redis cannot be reached |

Each user has one bucket for both endpoints, with 10 tokens and a refill of 1 per second.

### Operations

Actuator exposes `/actuator/health`, `/actuator/info` and `/actuator/prometheus`. All settings are in [`application.yaml`](src/main/resources/application.yaml) under `app.*`.

## Trade-offs and known limitations

The reasoning is recorded in three decision records:

- [ADR 001: Atomic Lua rate limiting that fails closed](docs/adr/001-atomic-lua-rate-limiting-fail-closed.md)
- [ADR 002: Seat locking strategies and benchmark](docs/adr/002-seat-locking-strategies-and-benchmark.md)
- [ADR 003: Payment idempotency and transactional outbox](docs/adr/003-payment-idempotency-and-transactional-outbox.md)

This is a reference implementation. Before production it would need:

- **Verified identity.** `X-User-Id` is trusted as sent, so a client can impersonate another user or avoid the rate limit by changing it. Use the `sub` claim of a validated JWT.
- **Server-side prices.** The client sends the amount, and nothing checks it against the seat.
- **Asynchronous payment.** The charge runs inside the database transaction and holds a connection. A crash right after the charge is not repaired automatically. A `PAYMENT_PENDING` saga with provider webhooks and reconciliation solves both.
- **A dead-letter topic.** A handler that keeps failing blocks its partition, and an event that Kafka always rejects blocks the relay.
- **Data retention.** `idempotency_records`, `processed_events` and published outbox rows are never deleted.

**When not to use this design:** with low contention or a single instance, a conditional `UPDATE` and a unique constraint are enough. The Redis guard, outbox and Kafka only pay off under heavy load, or when other systems need the events.
