package x.s;
import org.springframework.web.bind.annotation.*;
@RestController
public class ACtl extends BaseCtl<ASvc> { @GetMapping("/a") public Object get() { return handle(); } }
