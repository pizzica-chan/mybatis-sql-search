package com.example.app.event;

import com.example.app.mapper.UserMapper;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class AuditOnOrder {

    private UserMapper userMapper;

    @EventListener
    public void on(OrderPlaced event) {
        userMapper.insertAudit();
    }
}
