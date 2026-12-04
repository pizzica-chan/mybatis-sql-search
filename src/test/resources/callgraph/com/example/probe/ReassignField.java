package com.example.probe;

/** 初期値を new で作り、あとで入れ直すフィールド */
public class ReassignField {

    private Notifier n = new SmsNotifier();

    public void set(Notifier other) {
        this.n = other;
    }

    public void run() {
        n.send();
    }
}
