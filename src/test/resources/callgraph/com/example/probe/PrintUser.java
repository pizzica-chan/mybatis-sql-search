package com.example.probe;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** フィールドの名前で、XML で登録した inkPrinter を選ぶ */
@Service
public class PrintUser {

    @Autowired
    private Printer inkPrinter;

    public void run() {
        inkPrinter.print();
    }
}
