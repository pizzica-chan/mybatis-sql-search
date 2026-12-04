package com.example.probe;

public interface B extends A {

    @Override
    default String x() {
        return "b";
    }
}
