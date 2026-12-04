package com.example.app.job;

import com.example.app.mapper.UserMapper;
import org.springframework.context.event.EventListener;

/** コンストラクターの中で文を呼ぶ。new と this(...) でたどる */
public class Warmup {

    private final int count;

    Warmup(UserMapper userMapper) {
        this.count = userMapper.countUsers();
    }

    Warmup(UserMapper userMapper, boolean eager) {
        this(userMapper);
    }

    @EventListener
    public void onStart(Object event) {
        new Warmup(null, true);
    }
}
