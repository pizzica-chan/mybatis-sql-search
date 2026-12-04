package com.example.probe;

import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.TransactionStatus;

/** TransactionTemplate の execute(...) に渡すと、doInTransactionWithoutResult が動く */
public class SaveTask extends TransactionCallbackWithoutResult {

    @Override
    protected void doInTransactionWithoutResult(TransactionStatus status) {
        Dao.getInstance().save();
    }
}
