package com.example.probe;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 引数がフィールドと同じ名前。呼ぶのは引数で、どの実装も入りうる */
@Service
public class ParamShadow {

    @Autowired
    private Notifier mailNotifier;

    public void run(Notifier mailNotifier) {
        mailNotifier.send();
    }
}
