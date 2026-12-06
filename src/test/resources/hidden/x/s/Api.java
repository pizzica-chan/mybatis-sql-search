package x.s;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import x.m.AMapper;

@RestController
public class Api {
    private AMapper mapper;

    @GetMapping("/places")
    public Object places() { return new Places(mapper); }

    @GetMapping("/kind")
    public int kind() { return Places.Kind.X.go(mapper); }

    @GetMapping("/record")
    public Object record() { return new Places.R(mapper); }
}
