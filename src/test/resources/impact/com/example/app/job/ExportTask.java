package com.example.app.job;

import com.example.app.mapper.UserMapper;

/** スレッドプールで動かす処理。run() を直接呼ぶ場所は無い */
public class ExportTask implements Runnable {

    private UserMapper userMapper;

    @Override
    public void run() {
        userMapper.exportUsers();
    }
}
