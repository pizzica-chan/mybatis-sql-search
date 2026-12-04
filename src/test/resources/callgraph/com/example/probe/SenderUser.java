package com.example.probe;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class SenderUser {

    /** @Primary の FastSender */
    @Autowired
    private Sender sender;

    @Autowired
    @Qualifier("slow")
    private Sender slowOne;

    public void primary() {
        sender.post();
    }

    public void qualified() {
        slowOne.post();
    }
}
