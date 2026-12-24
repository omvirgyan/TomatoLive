package com.tomatolive.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMqConfig {

	public static final String EXCHANGE_DIRECT = "tomato.direct";

	public static final String QUEUE_DISPATCH = "dispatch";
	public static final String QUEUE_DISPATCH_RETRY = "dispatch.retry";
	public static final String QUEUE_OFFER_TIMER = "offer.timer";
	public static final String QUEUE_OFFER_EXPIRED = "offer.expired";
	public static final String QUEUE_DLQ = "tomato.dlq";

	public static final String ROUTING_DISPATCH = "dispatch";
	public static final String ROUTING_DISPATCH_RETRY = "dispatch.retry";
	public static final String ROUTING_OFFER_TIMER = "offer.timer";
	public static final String ROUTING_OFFER_EXPIRED = "offer.expired";
	public static final String ROUTING_DLQ = "tomato.dlq";

	public static final int DISPATCH_RETRY_TTL_MS = 5_000;
	public static final int OFFER_TIMER_TTL_MS = 30_000;

	@Bean
	public DirectExchange tomatoDirectExchange() {
		return new DirectExchange(EXCHANGE_DIRECT, true, false);
	}

	@Bean
	public Queue dispatchQueue() {
		return QueueBuilder.durable(QUEUE_DISPATCH)
				.deadLetterExchange(EXCHANGE_DIRECT)
				.deadLetterRoutingKey(ROUTING_DLQ)
				.build();
	}

	@Bean
	public Queue dispatchRetryQueue() {
		return QueueBuilder.durable(QUEUE_DISPATCH_RETRY)
				.ttl(DISPATCH_RETRY_TTL_MS)
				.deadLetterExchange(EXCHANGE_DIRECT)
				.deadLetterRoutingKey(ROUTING_DISPATCH)
				.build();
	}

	@Bean
	public Queue offerTimerQueue() {
		return QueueBuilder.durable(QUEUE_OFFER_TIMER)
				.ttl(OFFER_TIMER_TTL_MS)
				.deadLetterExchange(EXCHANGE_DIRECT)
				.deadLetterRoutingKey(ROUTING_OFFER_EXPIRED)
				.build();
	}

	@Bean
	public Queue offerExpiredQueue() {
		return QueueBuilder.durable(QUEUE_OFFER_EXPIRED)
				.deadLetterExchange(EXCHANGE_DIRECT)
				.deadLetterRoutingKey(ROUTING_DLQ)
				.build();
	}

	@Bean
	public Queue tomatoDlq() {
		return QueueBuilder.durable(QUEUE_DLQ).build();
	}

	@Bean
	public Binding dispatchBinding(Queue dispatchQueue, DirectExchange tomatoDirectExchange) {
		return BindingBuilder.bind(dispatchQueue).to(tomatoDirectExchange).with(ROUTING_DISPATCH);
	}

	@Bean
	public Binding dispatchRetryBinding(Queue dispatchRetryQueue, DirectExchange tomatoDirectExchange) {
		return BindingBuilder.bind(dispatchRetryQueue).to(tomatoDirectExchange).with(ROUTING_DISPATCH_RETRY);
	}

	@Bean
	public Binding offerTimerBinding(Queue offerTimerQueue, DirectExchange tomatoDirectExchange) {
		return BindingBuilder.bind(offerTimerQueue).to(tomatoDirectExchange).with(ROUTING_OFFER_TIMER);
	}

	@Bean
	public Binding offerExpiredBinding(Queue offerExpiredQueue, DirectExchange tomatoDirectExchange) {
		return BindingBuilder.bind(offerExpiredQueue).to(tomatoDirectExchange).with(ROUTING_OFFER_EXPIRED);
	}

	@Bean
	public Binding tomatoDlqBinding(Queue tomatoDlq, DirectExchange tomatoDirectExchange) {
		return BindingBuilder.bind(tomatoDlq).to(tomatoDirectExchange).with(ROUTING_DLQ);
	}

	@Bean
	public RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
		return new RabbitAdmin(connectionFactory);
	}

}
