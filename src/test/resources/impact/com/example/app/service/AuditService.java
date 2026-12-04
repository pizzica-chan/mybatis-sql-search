package com.example.app.service;

import org.springframework.scheduling.annotation.Scheduled;

/** 親クラスのメソッドを上書きし、super で親クラスのほうを呼ぶ */
public class AuditService extends BaseService {

    @Override
    protected Object loadFirst() {
        return null;
    }

    @Scheduled(fixedDelay = 1000)
    public void audit() {
        super.loadFirst();
    }
}
