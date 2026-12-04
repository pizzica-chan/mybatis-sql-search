package com.example.app.greet;

public class GreetUser {

    private Greeter greeter;

    public String greet() {
        return greeter.hi();
    }
}
