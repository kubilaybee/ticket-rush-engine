package com.kubilay.ticketrush.outbox;

import java.util.UUID;

record OutboxEvent(UUID id, String aggregateId, String eventType, String payload) {

}
