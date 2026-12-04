package com.example.app.web;

import com.example.app.service.UserService;
import java.util.Map;

public class ApiController implements UsersApi {

    private UserService userService;

    @Override
    public Map<String, Object> get(long id) {
        return userService.find(id);
    }
}
