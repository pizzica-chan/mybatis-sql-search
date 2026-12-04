package com.example.app.notify;

/** 実装が複数あるインターフェース。Spring は @Qualifier やフィールドの名前で注入する Bean を選ぶ */
public interface NotifyService {

    void send();
}
