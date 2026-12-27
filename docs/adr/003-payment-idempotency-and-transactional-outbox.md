# ADR 003: Payment idempotency and transactional outbox

**Status:** Accepted

## Context

A client that times out during checkout will retry, and must not be charged twice. After a successful payment, a ticket must be issued even if Kafka is down. Writing to PostgreSQL and Kafka separately cannot guarantee that, because either write can fail after the other has succeeded.

## Decision 1: Idempotency as an aspect

`@Idempotent` wraps the controller method and requires an `Idempotency-Key` header.

- **Fingerprint.** A SHA-256 hash covers the HTTP method, URI, user id and request body. The body is serialised by a dedicated Jackson 3 mapper that sorts keys and strips trailing zeros, so `100` and `100.00` match. Reusing a key for a different request returns `422`.
- **Single execution.** The primary key of `idempotency_records` decides who runs. A Redis lock in front of it only saves load, and requests continue without it if Redis fails.
- **`REQUIRES_NEW` store.** Each write to the record commits on its own, so a concurrent duplicate sees `IN_PROGRESS` immediately and gets `409`. Sharing the checkout transaction would hide the record until the payment had finished.
- **Failures release the key.** If the checkout throws, the record is deleted and the same key can be retried.

## Decision 2: Charge inside the database transaction

`PaymentCheckoutService` marks the seat `SOLD`, confirms the reservation, calls `PaymentGateway.charge` and inserts the outbox event in one transaction. The row lock keeps anyone else from taking the seat during the charge, and a declined charge rolls everything back without compensation logic.

This is a deliberate simplification, and it has real costs:

- Each checkout holds a database connection for as long as the payment provider takes to answer. With 10 connections and a 2-second provider, one instance tops out at about 5 checkouts per second.
- A crash after the charge but before the commit leaves a charge that the database does not know about, and a key that stays `IN_PROGRESS`. Nothing repairs this automatically.
- If the transaction fails after the charge, the client must retry with the *same* key. The gateway contract requires at most one charge per key. A new key could charge again.

**In production** this should be a saga:

1. Commit a `PAYMENT_PENDING` state.
2. Call the provider outside any transaction.
3. Finish or compensate when the provider's webhook arrives, with a reconciliation job for payments that never get one.

It was left out because it adds states, a webhook endpoint and a recovery job that the simulated gateway cannot exercise meaningfully.

## Decision 3: Transactional outbox

The `TICKET_ISSUED` event is inserted into `outbox_events` in the checkout transaction, so the sale and the event commit together or not at all.

- **Relay.** `OutboxKafkaRelay` polls pending rows with `FOR UPDATE SKIP LOCKED`, so several instances can run without claiming the same rows. It publishes with the seat id as the partition key and marks a row `PUBLISHED` only after the broker acknowledges it.
- **Outage.** The relay stops at the first failure and leaves the remaining rows `PENDING`. Checkout does not notice, and the next poll tries again.
- **Duplicates.** Delivery is at least once. `TicketIssuedConsumer` inserts the event id into `processed_events` in the same transaction as the ticket issuance, and skips ids that already exist. This makes *database* effects happen once. An email or external call made by a handler could still repeat after a rollback.

## Consequences

- **No dead-letter topic.** A failing handler is retried indefinitely with backoff (1 s up to 30 s), so no paid ticket is dropped, but it blocks its partition meanwhile. A message that is not valid JSON is logged and skipped. Production needs a DLT with alerting for both cases.
- **The relay can be blocked too.** An event that Kafka always rejects stays first in line and holds up everything behind it. The schema already allows a `FAILED` status for parking such events, but nothing sets it yet.
- **Throughput is limited.** With the default batch of 50 and a 500 ms delay between polls, one instance publishes fewer than 100 events per second.
- **Nothing is cleaned up.** `idempotency_records`, `processed_events` and published `outbox_events` rows grow forever. Production needs a retention job, and `processed_events` must be kept for longer than Kafka can redeliver.
