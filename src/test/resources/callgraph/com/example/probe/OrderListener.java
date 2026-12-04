package com.example.probe;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class OrderListener {

    @EventListener
    public void on(OrderCreated event) {
    }

    @EventListener
    public void on(OrderCancelled event) {
    }

    /** 親クラスのイベントを受け取る */
    @EventListener(OrderEvent.class)
    public void any() {
    }
}
