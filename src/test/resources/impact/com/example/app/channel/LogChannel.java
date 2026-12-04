package com.example.app.channel;

/** @Bean のメソッドの中で作るが、返さないので Bean ではない */
public class LogChannel implements Channel {

    @Override
    public void open() {
    }
}
