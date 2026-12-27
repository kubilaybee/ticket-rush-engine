# ADR 002: Seat locking strategies and benchmark

**Status:** Accepted

## Context

Many users try to hold the same seat at the same moment, and exactly one may succeed. Reading the seat and then writing it without protection oversells: in the benchmark, the naive version gave one seat to 10 users.

## Options

All three are implemented behind `SeatLockStrategy` and can be selected per request with `?strategy=`.

| Strategy | Mechanism | Statements for the winner | Statements for a typical loser |
|---|---|---:|---:|
| `PESSIMISTIC` | `SELECT ... FOR UPDATE`, then update | 3 | 1, after queueing for the row lock |
| `OPTIMISTIC` | Plain `SELECT`, then `saveAndFlush` checked by `@Version` | 3 | 1, without a lock |
| `CONDITIONAL_UPDATE` | `UPDATE ... WHERE` the seat is available or its hold has expired | 2 | 2 |

`saveAndFlush` matters for the optimistic strategy. Without it, the version conflict would surface at commit, outside the method that translates it into a `409`.

## Benchmark

100 threads compete for one seat, with a HikariCP pool of 10. The Redis guard is bypassed so that all contention reaches PostgreSQL. These are the results of a single local run.

| Strategy | Success | Oversold | Total (ms) | p50 (ms) | p95 (ms) | p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|
| `PESSIMISTIC` | 1 | 0 | 266.1 | 145.5 | 252.0 | 260.7 |
| `OPTIMISTIC` | 1 | 0 | 68.7 | 40.9 | 62.6 | 64.8 |
| `CONDITIONAL_UPDATE` | 1 | 0 | 108.4 | 60.7 | 101.9 | 103.9 |

**Why optimistic beat conditional update here.** This race measures how quickly 99 losers can be turned away.

- Once the winner has committed, an optimistic loser needs one round-trip: a plain `SELECT` shows the seat is held, and the request stops. Only requests that read the seat before that commit go on to an `UPDATE` that fails the version check.
- A conditional-update loser needs two: the `UPDATE` matches no row, and a second query then distinguishes "seat taken" (`409`) from "seat does not exist" (`404`).
- With 10 connections for 100 threads, most of the latency is time spent waiting for a connection. An extra round-trip per loser therefore delays everyone still in the queue.

**Why pessimistic was slowest.** Every request takes the row lock, including those that only find out the seat is gone. They pass through it one at a time, and each waiting transaction occupies a pooled connection.

## Decision

`CONDITIONAL_UPDATE` is the default (`app.reservation.default-strategy`). It needs the fewest statements when the hold succeeds, checks and writes in one atomic statement, and leaves no gap between read and write. Its extra query affects only losers, and in normal operation the Redis guard turns most of those away before they reach PostgreSQL.

Optimistic is a good choice where most requests lose and no guard sits in front. Pessimistic suits longer critical sections, where redoing lost work costs more than waiting.

## PostgreSQL is the source of truth

`SeatHoldGuard` runs `SET NX` with a TTL on `hold:seat:{seatId}` before the database is touched. It is an optimisation, not a lock that correctness depends on. Redis can evict the key, lose it in a failover, or let it expire while a request is paused. In each case the next request reaches PostgreSQL, which rejects it. `SeatReservationIT` proves this by deleting the key and trying a second hold.

## Consequences

- The benchmark covers one hot seat. It says nothing about throughput across many seats, where the conditional update's shorter winning path matters more.
- Absolute numbers depend on the machine. Compare the strategies with each other, not with other systems.
- Taking over an expired hold leaves the previous user's reservation row `ACTIVE`. Checkout checks `expires_at`, so it cannot be paid for, but reports must not count `ACTIVE` rows alone.
