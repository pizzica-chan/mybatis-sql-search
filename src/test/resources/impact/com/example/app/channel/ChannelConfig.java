package com.example.app.channel;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChannelConfig {

    @Bean
    public Channel pushChannel() {
        PushChannel channel = new PushChannel(new LogChannel());
        return channel;
    }
}
