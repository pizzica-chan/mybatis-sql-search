package g;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 型変数を 2 段の親クラスでたどる */
@RestController
public class Ctl2 extends Mid<Svc> {
    @GetMapping("/10") public int e10() { return service.a2(); }
}
