package com.example.app.notify;

import com.example.app.mapper.UserMapper;
import org.springframework.stereotype.Service;

@Service
public class MailNotifyService implements NotifyService {

    private UserMapper userMapper;

    @Override
    public void send() {
        userMapper.insertMail();
    }
}
