package com.example.probe;

/** new で作ったあとに別のクラスを入れ直す変数 */
public class ReassignLocal {

    public void run(boolean mail) {
        Notifier n = new SmsNotifier();
        if (mail) {
            n = new MailNotifier();
        }
        n.send();
    }
}
