package com.example.probe;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

    private ApplicationEventPublisher publisher;

    public void place() {
        publisher.publishEvent(new OrderCreated());
    }

    public void placeLater() {
        OrderCreated event = new OrderCreated();
        publisher.publishEvent(event);
    }
}
