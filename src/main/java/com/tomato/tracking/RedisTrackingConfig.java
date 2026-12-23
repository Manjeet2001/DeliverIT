package com.tomato.tracking;

import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class RedisTrackingConfig {

    @Bean
    public RedisMessageListenerContainer trackingMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            TrackingHub trackingHub
    ) {
        MessageListener listener = (message, pattern) -> {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            trackingHub.handleRedisMessage(channel, body);
        };

        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(listener, new PatternTopic(TrackingHub.CHANNEL_PREFIX + "*"));
        return container;
    }
}
