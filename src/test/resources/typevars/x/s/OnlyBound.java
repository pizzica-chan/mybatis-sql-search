package x.s;
import org.springframework.web.bind.annotation.*;
@RestController
public class OnlyBound extends BaseLocal<BSvc> { @GetMapping("/b") public Object b() { return go(); } }
