package com.example.probe;

import org.springframework.transaction.support.TransactionTemplate;

public class TxUser {

    private TransactionTemplate tx;

    public void run() {
        tx.execute(new SaveTask());
    }
}
