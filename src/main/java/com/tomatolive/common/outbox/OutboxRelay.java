package com.tomatolive.common.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxRelay {

	private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

	private final OutboxRelayTransactionService transactionService;

	public OutboxRelay(OutboxRelayTransactionService transactionService) {
		this.transactionService = transactionService;
	}

	@Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:500}")
	public void pollAndPublish() {
		try {
			transactionService.publishNextBatch();
		} catch (Exception ex) {
			log.warn("Outbox relay tick failed (will retry on next poll): {}", ex.getMessage());
		}
	}

}
