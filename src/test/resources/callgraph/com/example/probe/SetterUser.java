package com.example.probe;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/** setter で受け取るフィールド */
@Service
public class SetterUser {

    private Notifier target;

    @Autowired
    public void setTarget(@Qualifier("smsNotifier") Notifier n) {
        this.target = n;
    }

    public void run() {
        target.send();
    }
}
