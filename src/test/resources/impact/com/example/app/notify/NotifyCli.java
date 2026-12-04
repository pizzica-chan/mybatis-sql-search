package com.example.app.notify;

/** 宣言はインターフェースの型で、new で作ったクラスが決まっている */
public class NotifyCli {

    public static void main(String[] args) {
        NotifyService service = new SmsNotifyService();
        service.send();
    }
}
