package com.example.probe;

import java.util.List;

/** ラムダの引数（型を書かない）からの呼び出し */
public class LambdaUser {

    public void all(List<Notifier> notifiers) {
        notifiers.forEach(n -> n.send());
    }

    public void typed(List<Notifier> notifiers) {
        for (Notifier n : notifiers) {
            n.send();
        }
    }
}
