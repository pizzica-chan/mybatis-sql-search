package com.example.probe;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
public class SenderConfig {

    @Bean
    @Primary
    public Sender fastSender() {
        return new FastSender();
    }

    @Bean
    @Qualifier("slow")
    public Sender anotherSender() {
        return new SlowSender();
    }
}
