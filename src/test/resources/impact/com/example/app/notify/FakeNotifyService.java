package com.example.app.notify;

import com.example.app.mapper.UserMapper;

/** Bean ではない実装（テスト用の偽物など）。Spring はこれを注入しない */
public class FakeNotifyService implements NotifyService {

    private UserMapper userMapper;

    @Override
    public void send() {
        userMapper.insertMail();
    }
}
