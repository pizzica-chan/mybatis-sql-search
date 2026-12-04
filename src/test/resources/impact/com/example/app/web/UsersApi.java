package com.example.app.web;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;

/** OpenAPI Generator で作るような、マッピングだけを書いたインターフェース */
public interface UsersApi {

    @GetMapping("/api/users/{id}")
    Map<String, Object> get(long id);
}
