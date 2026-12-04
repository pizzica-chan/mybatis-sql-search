package com.example.app.greet;

public interface Greeter {

    default String hi() {
        return "default";
    }
}
