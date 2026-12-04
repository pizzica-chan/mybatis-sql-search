package com.example.app.service;

import org.junit.jupiter.api.Test;

class UserServiceTest {

    private UserServiceImpl service;

    @Test
    void find() {
        service.find(1L);
    }
}
