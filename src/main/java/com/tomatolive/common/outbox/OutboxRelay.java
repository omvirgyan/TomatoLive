package com.tomatolive.common.outbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

	private final OutboxRelayTransactionService transactionService;
	private final OutboxProperties properties;

	@Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:500}")
	public void pollAndPublish() {
		if (!properties.isRelayEnabled()) {
			return;
		}
		try {
			transactionService.publishNextBatch();
		} catch (Exception ex) {
			log.warn("Outbox relay tick failed (will retry on next poll): {}", ex.getMessage());
		}
	}

}
