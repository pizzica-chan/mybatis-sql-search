package com.example.app.web;

import com.example.app.service.UserService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/{id}")
    public Map<String, Object> show(@PathVariable long id) {
        return userService.find(id);
    }

    @PostMapping(path = "/{id}/email")
    public void changeEmail(@PathVariable long id, String email) {
        userService.changeEmail(id, email);
    }

    /** ラムダの中の呼び出しは、それを書いたメソッドの呼び出しにする */
    @RequestMapping(value = {"", "/all"}, method = RequestMethod.GET)
    public void list(List<Long> ids) {
        ids.forEach(id -> userService.find(id));
    }
}
