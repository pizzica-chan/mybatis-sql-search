package com.example.app.channel;

import org.springframework.stereotype.Service;

@Service
public class ChannelUser {

    private final Channel channel;

    public ChannelUser(Channel channel) {
        this.channel = channel;
    }

    public void use() {
        channel.open();
    }
}
