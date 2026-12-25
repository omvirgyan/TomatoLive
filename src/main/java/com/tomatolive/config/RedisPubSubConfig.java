package com.tomatolive.config;

import com.tomatolive.tracking.service.TrackingPublisherService;
import com.tomatolive.tracking.service.TrackingSseRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class RedisPubSubConfig {

	@Bean
	public RedisMessageListenerContainer redisMessageListenerContainer(
			RedisConnectionFactory connectionFactory,
			TrackingSseRegistry trackingSseRegistry
	) {
		RedisMessageListenerContainer container = new RedisMessageListenerContainer();
		container.setConnectionFactory(connectionFactory);
		container.addMessageListener(
				trackingSseRegistry,
				new PatternTopic(TrackingPublisherService.CHANNEL_PREFIX + "*")
		);
		return container;
	}

}
