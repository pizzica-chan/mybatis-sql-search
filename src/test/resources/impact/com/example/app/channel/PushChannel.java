package com.example.app.channel;

public class PushChannel implements Channel {

    private final Channel fallback;

    public PushChannel(Channel fallback) {
        this.fallback = fallback;
    }

    @Override
    public void open() {
    }
}
