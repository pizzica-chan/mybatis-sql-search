package com.example.app.service;

import com.example.app.mapper.UserMapper;

public abstract class BaseService {

    protected UserMapper mapper;

    protected Object loadFirst() {
        return mapper.findById(1L);
    }
}
