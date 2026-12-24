package com.tomatolive.dispatch.consumer;

import java.io.IOException;
import java.util.Map;

import com.rabbitmq.client.Channel;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.service.DispatchProperties;
import com.tomatolive.dispatch.service.OfferExpiryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class OfferExpiryConsumer {

	private static final Logger log = LoggerFactory.getLogger(OfferExpiryConsumer.class);
	private static final String HEADER_RETRY_COUNT = "x-retry-count";

	private final OfferExpiryService offerExpiryService;
	private final RabbitTemplate rabbitTemplate;
	private final DispatchProperties properties;
	private final ObjectMapper objectMapper;

	public OfferExpiryConsumer(
			OfferExpiryService offerExpiryService,
			RabbitTemplate rabbitTemplate,
			DispatchProperties properties,
			ObjectMapper objectMapper
	) {
		this.offerExpiryService = offerExpiryService;
		this.rabbitTemplate = rabbitTemplate;
		this.properties = properties;
		this.objectMapper = objectMapper;
	}

	@RabbitListener(queues = RabbitMqConfig.QUEUE_OFFER_EXPIRED)
	public void onOfferExpiredMessage(Message message, Channel channel) throws IOException {
		long deliveryTag = message.getMessageProperties().getDeliveryTag();
		try {
			Long offerId = extractLongField(message.getBody(), "offer_id");
			if (offerId == null) {
				log.error("Malformed offer.expired message missing offer_id; routing to DLQ");
				routeToDlq(message, "missing_offer_id");
				channel.basicAck(deliveryTag, false);
				return;
			}

			// Commit DB transaction BEFORE acknowledging RabbitMQ message
			offerExpiryService.expireOffer(offerId);
			channel.basicAck(deliveryTag, false);
		} catch (Exception ex) {
			handleFailure(message, channel, deliveryTag, ex);
		}
	}

	private void handleFailure(Message original, Channel channel, long deliveryTag, Exception ex) throws IOException {
		int attempt = currentRetryCount(original);
		try {
			if (attempt >= properties.getMaxRetryAttempts()) {
				log.error("Offer expiry message failed after {} attempts; routing to DLQ: {}", attempt, ex.getMessage());
				routeToDlq(original, ex.getMessage());
			} else {
				int nextAttempt = attempt + 1;
				log.warn("Offer expiry message failed (attempt {}/{}); retrying: {}",
						attempt, properties.getMaxRetryAttempts(), ex.getMessage());
				MessageProperties retryProps = copyPersistentProps(original);
				retryProps.setHeader(HEADER_RETRY_COUNT, nextAttempt);
				rabbitTemplate.send(
						RabbitMqConfig.EXCHANGE_DIRECT,
						RabbitMqConfig.ROUTING_OFFER_EXPIRED,
						new Message(original.getBody(), retryProps)
				);
			}
			channel.basicAck(deliveryTag, false);
		} catch (Exception republishEx) {
			log.error("Failed to republish offer.expired message; nacking with requeue", republishEx);
			channel.basicNack(deliveryTag, false, true);
		}
	}

	private void routeToDlq(Message original, String reason) {
		MessageProperties dlqProps = copyPersistentProps(original);
		dlqProps.setHeader("x-original-queue", RabbitMqConfig.QUEUE_OFFER_EXPIRED);
		dlqProps.setHeader("x-failure-reason", reason == null ? "unknown" : reason);
		rabbitTemplate.send(
				RabbitMqConfig.EXCHANGE_DIRECT,
				RabbitMqConfig.ROUTING_DLQ,
				new Message(original.getBody(), dlqProps)
		);
	}

	private static int currentRetryCount(Message message) {
		Object header = message.getMessageProperties().getHeader(HEADER_RETRY_COUNT);
		if (header instanceof Number n) {
			return n.intValue();
		}
		return 1;
	}

	private static MessageProperties copyPersistentProps(Message original) {
		MessageProperties props = new MessageProperties();
		props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
		if (original.getMessageProperties().getMessageId() != null) {
			props.setMessageId(original.getMessageProperties().getMessageId());
		}
		return props;
	}

	@SuppressWarnings("unchecked")
	private Long extractLongField(byte[] body, String field) {
		Map<String, Object> map = objectMapper.readValue(body, Map.class);
		Object val = map.get(field);
		if (val instanceof Number n) {
			return n.longValue();
		}
		if (val instanceof String s && !s.isBlank()) {
			return Long.parseLong(s);
		}
		return null;
	}

}
