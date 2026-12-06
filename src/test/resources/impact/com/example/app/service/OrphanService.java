package com.example.app.service;

import com.example.app.mapper.UserMapper;

/** どこからも呼ばれないサービス */
public class OrphanService {

    private UserMapper userMapper;

    public Object orphan(long userId) {
        return userMapper.findOrders(userId);
    }

    /** private で、クラスの中からも呼んでいない */
    private Object unused() {
        return userMapper.findOrders(0L);
    }
}
