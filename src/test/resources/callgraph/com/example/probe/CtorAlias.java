package com.example.probe;

import org.springframework.stereotype.Service;

/** コンストラクターの引数の名前（mailNotifier）で Bean が決まる。フィールドの名前は違う */
@Service
public class CtorAlias {

    private final Notifier target;

    public CtorAlias(Notifier mailNotifier) {
        this.target = mailNotifier;
    }

    public void run() {
        target.send();
    }
}
