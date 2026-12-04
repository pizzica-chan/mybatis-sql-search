package com.example.probe;

import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

@Component
public class AuditListener implements ApplicationListener<OrderCreated> {

    @Override
    public void onApplicationEvent(OrderCreated event) {
    }
}
