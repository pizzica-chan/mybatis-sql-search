package x.s;
import org.springframework.web.bind.annotation.*;
@RestController
public class Gen {
  @GetMapping("/gen") public Object g() { return call(new ASvc()); }
  <T extends Svc> Object call(T t) { return t.run(); }
}
