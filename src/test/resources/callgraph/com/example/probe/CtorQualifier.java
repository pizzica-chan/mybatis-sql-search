package com.example.probe;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class CtorQualifier {

    private final Notifier out;

    public CtorQualifier(@Qualifier("smsNotifier") Notifier n) {
        out = n;
    }

    public void run() {
        out.send();
    }
}
