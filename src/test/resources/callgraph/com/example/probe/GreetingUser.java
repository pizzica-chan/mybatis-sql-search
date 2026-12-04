package com.example.probe;

import org.springframework.beans.factory.annotation.Autowired;

@UseCase("greetingUser")
public class GreetingUser {

    @Autowired
    private Greeting greeting;

    public void run() {
        greeting.say();
    }
}
