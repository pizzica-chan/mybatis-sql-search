package com.example.app.event;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
public class OrderAppService {

    private final ApplicationEventPublisher publisher;

    public OrderAppService(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    public void place() {
        publisher.publishEvent(new OrderPlaced());
    }
}
