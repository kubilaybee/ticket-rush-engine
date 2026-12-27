package com.kubilay.ticketrush.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Separate from the relay, because a call within the same class would bypass its transaction.
 */
@Component
@ConditionalOnBooleanProperty("app.outbox.enabled")
class OutboxRelayScheduler {

	private final OutboxKafkaRelay relay;

	OutboxRelayScheduler(OutboxKafkaRelay relay) {
		this.relay = relay;
	}

	@Scheduled(fixedDelayString = "${app.outbox.poll-delay:500ms}")
	void poll() {
		relay.relayBatch();
	}

}
