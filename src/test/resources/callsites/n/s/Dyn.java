package n.s;
import n.m.DMapper;
import org.springframework.web.bind.annotation.*;

@RestController
public class Dyn {
    private DMapper dMapper;
    @GetMapping("/dyn") public Object list() { return dMapper.select(c -> c.where(id, isEqualTo(1L))); }
}
