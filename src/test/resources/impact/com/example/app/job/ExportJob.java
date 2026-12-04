package com.example.app.job;

import java.util.concurrent.ExecutorService;
import org.springframework.scheduling.annotation.Scheduled;

public class ExportJob {

    private ExecutorService executor;

    @Scheduled(cron = "0 0 1 * * *")
    public void export() {
        executor.execute(new ExportTask());
    }
}
