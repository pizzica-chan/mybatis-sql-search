package com.example.app.service;

import java.util.Map;

public interface UserService {

    Map<String, Object> find(long id);

    void changeEmail(long id, String email);
}
