package com.example.app.notify;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import javax.annotation.Resource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NotifyController {

    /** フィールドの名前が Bean の名前と同じなので、MailNotifyService を注入する */
    @Autowired
    private NotifyService mailNotifyService;

    @Autowired
    @Qualifier("smsNotifyService")
    private NotifyService notifier;

    /** どの Bean か決まらない（実際には起動に失敗する書き方だが、候補を 2 つとも残す） */
    @Autowired
    private NotifyService notifyService;

    /** 名前を書かない @Resource は、フィールドの名前の Bean（smsNotifyService）を注入する */
    @Resource
    private NotifyService smsNotifyService;

    /** その名前の Bean が無いので、型で選ぶ（Bean ではない FakeNotifyService は入らない） */
    @Resource
    private NotifyService otherNotifier;

    @PostMapping("/notify/mail")
    public void mail() {
        mailNotifyService.send();
    }

    @PostMapping("/notify/sms")
    public void sms() {
        notifier.send();
    }

    @PostMapping("/notify/any")
    public void any() {
        notifyService.send();
    }

    @PostMapping("/notify/resource")
    public void byResource() {
        smsNotifyService.send();
    }

    @PostMapping("/notify/other")
    public void byResourceType() {
        otherNotifier.send();
    }
}
