package com.example.app.role;

import com.example.app.mapper.UserMapper;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RoleController {

    private UserMapper userMapper;

    /** findUserWithRoles の resultMap が、findRoles も実行する */
    @GetMapping("/users/{id}/roles")
    public Map<String, Object> roles(@PathVariable long id) {
        return userMapper.findUserWithRoles(id);
    }
}
