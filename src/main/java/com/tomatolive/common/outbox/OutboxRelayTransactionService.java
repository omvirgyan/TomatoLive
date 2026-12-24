package com.tomatolive.common.outbox;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.tomatolive.config.RabbitMqConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class OutboxRelayTransactionService {

	private static final Logger log = LoggerFactory.getLogger(OutboxRelayTransactionService.class);

	private final OutboxEventRepository outboxEventRepository;
	private final RabbitTemplate rabbitTemplate;
	private final OutboxProperties properties;
	private final ObjectMapper objectMapper;
	private final Clock clock;

	public OutboxRelayTransactionService(
			OutboxEventRepository outboxEventRepository,
			RabbitTemplate rabbitTemplate,
			OutboxProperties properties,
			ObjectMapper objectMapper,
			Clock clock
	) {
		this.outboxEventRepository = outboxEventRepository;
		this.rabbitTemplate = rabbitTemplate;
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.clock = clock;
	}

	@Transactional
	public int publishNextBatch() {
		List<OutboxEvent> events = outboxEventRepository.claimUnpublishedBatchForUpdateSkipLocked(
				properties.getBatchSize()
		);
		if (events.isEmpty()) {
			return 0;
		}

		int publishedCount = 0;
		for (OutboxEvent event : events) {
			if (!publishAndAwaitConfirm(event)) {
				// Stop batch on broker outage/nack; unpublished rows remain untouched for next 500ms tick
				break;
			}
			event.setPublishedAt(clock.instant());
			outboxEventRepository.save(event);
			publishedCount++;
		}
		return publishedCount;
	}

	private boolean publishAndAwaitConfirm(OutboxEvent event) {
		try {
			byte[] body = objectMapper.writeValueAsBytes(event.getPayload());
			MessageProperties props = new MessageProperties();
			props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
			props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
			props.setMessageId(String.valueOf(event.getId()));
			props.setHeader("x-outbox-id", event.getId());

			Object ttlOverride = event.getPayload().get("ttl_ms");
			if (ttlOverride instanceof Number num && num.longValue() > 0) {
				props.setExpiration(String.valueOf(num.longValue()));
			}

			Message message = new Message(body, props);
			CorrelationData correlationData = new CorrelationData(event.getId() + "-" + UUID.randomUUID());

			rabbitTemplate.send(RabbitMqConfig.EXCHANGE_DIRECT, event.getRoutingKey(), message, correlationData);

			CorrelationData.Confirm confirm = correlationData.getFuture()
					.get(properties.getConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
			if (confirm != null && confirm.ack()) {
				return true;
			}
			log.warn("RabbitMQ publisher confirm NACK for outboxId={} routingKey={} reason={}",
					event.getId(), event.getRoutingKey(), confirm == null ? "null" : confirm.reason());
			return false;
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			log.warn("Outbox relay interrupted while awaiting confirm for outboxId={}", event.getId());
			return false;
		} catch (Exception ex) {
			log.warn("RabbitMQ publish failed for outboxId={} routingKey={}: {}",
					event.getId(), event.getRoutingKey(), ex.getMessage());
			return false;
		}
	}

}
