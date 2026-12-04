package com.example.app.role;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RoleApi extends BaseRoleApi {

    @GetMapping("/api/users/{id}/roles")
    public Map<String, Object> roles(@PathVariable long id) {
        return mapper().findUserWithRoles(id);
    }
}
