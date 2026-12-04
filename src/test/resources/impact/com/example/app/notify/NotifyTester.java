package com.example.app.notify;

/** Bean ではないクラス。フィールドに何を入れるかはプログラムが決めるので、どの実装も呼びうる */
public class NotifyTester {

    private NotifyService notifyService;

    public void check() {
        notifyService.send();
    }
}
