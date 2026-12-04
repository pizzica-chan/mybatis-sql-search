package com.example.app.job;

import com.example.app.service.AdminService;

public class Main {

    public static void main(String[] args) {
        var service = new AdminService();
        service.reset();
    }
}
