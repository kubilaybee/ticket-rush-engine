# ADR 001: Atomic Lua rate limiting that fails closed

**Status:** Accepted

## Context

A flash sale attracts bots that send bursts from many connections at once. The limiter has to be exact under parallel requests, work across application instances, and behave predictably when Redis is down.

## Decision

`@RateLimited` endpoints consume one token from a per-user token bucket. The whole decision runs in one Redis script, [`token_bucket.lua`](../../src/main/resources/scripts/token_bucket.lua), called with `EVALSHA`: read the bucket, refill it, consume a token, write it back and set its TTL.

**Why not `INCR` + `EXPIRE`**

- They are two commands. A crash between them leaves a counter without a TTL, which blocks that user until someone deletes the key.
- Moving both into a script fixes the atomicity, but not the algorithm. A fixed window still lets through up to twice the limit around a window boundary. A token bucket caps the burst at `capacity` and refills continuously.

**Why Redis `TIME`**

Refill depends on elapsed time. Using the Redis clock gives every application instance the same clock, so skew between instances cannot create or destroy tokens. The script also ignores backward clock steps.

**Why `PEXPIRE` on every call**

The bucket and its TTL are written together, so no bucket can exist without one. The TTL is twice the time a full refill takes, and at least 60 seconds. An expired bucket was already full, so expiry never grants extra tokens.

## Failure policy

The two uses of Redis on the hold path fail in opposite directions, because they protect different things.

| Component | Redis unavailable | Reason |
|---|---|---|
| Rate limiter | Fail closed: `503 RATE_LIMITER_UNAVAILABLE` | Nothing behind it enforces the limit. Failing open would send unfiltered bot traffic to PostgreSQL when the system is already degraded. |
| `SeatHoldGuard` | Fail open: continue to PostgreSQL | It only saves load. PostgreSQL still decides who gets the seat, so skipping it cannot oversell. |

Both booking endpoints are rate limited. During a full Redis outage a request is therefore rejected at the edge and never reaches the guard. The guard's fail-open path covers a lost key, or a Redis failure between the two calls.

## Consequences

- Redis availability is booking availability. Production needs a replicated Redis with automatic failover.
- While Redis is down, a request can wait up to `app.rate-limit.redis-command-timeout` (1 s) before its `503`. There is no circuit breaker, so those waits occupy request threads.
- **Identity is the weak point.** The bucket key is the raw `X-User-Id` header, or the client IP if the header is missing or longer than 64 characters. A client can send a new id with each request and get a new bucket each time. In production the key must come from a verified identity, such as the `sub` claim of a validated JWT, combined with an IP or device limit in front of authentication.
