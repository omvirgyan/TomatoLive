package com.tomatolive.common.outbox;

import java.time.Clock;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OutboxService {

	private final OutboxEventRepository outboxEventRepository;
	private final Clock clock;

	public OutboxService(OutboxEventRepository outboxEventRepository, Clock clock) {
		this.outboxEventRepository = outboxEventRepository;
		this.clock = clock;
	}

	/**
	 * Persists an outbox event inside the caller's active MySQL transaction so DB state and
	 * outbound messaging intent commit atomically.
	 */
	@Transactional
	public OutboxEvent enqueue(String routingKey, Map<String, Object> payload) {
		return outboxEventRepository.save(new OutboxEvent(routingKey, payload, clock.instant()));
	}

	@Transactional(readOnly = true)
	public long countUnpublished() {
		return outboxEventRepository.countByPublishedAtIsNull();
	}

}
