package com.example.app.job;

import com.example.app.service.AdminService;
import org.springframework.scheduling.annotation.Scheduled;

public class Jobs {

    private AdminService adminService;

    @Scheduled(cron = "0 0 3 * * *")
    public void nightly() {
        new Runner().run();
    }

    private void report() {
        adminService.report();
    }

    /** 入れ子のクラスから、外側のクラスのメソッドを呼ぶ */
    class Runner {
        void run() {
            report();
        }
    }
}
