package n.s;
import n.m.TMapper;
import java.util.function.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class Lam {
    private TMapper mapper;
    private final Runnable task = () -> mapper.touch(1);
    private final Supplier<Integer> sup = () -> mapper.touch(2);
    private static final Function<TMapper, Integer> FN = m -> m.touch(3);
    private final Runnable ref = this::work;
    private void work() { mapper.touch(4); }

    @GetMapping("/a") public void a() { task.run(); }
    @GetMapping("/b") public void b() { sup.get(); }
    @GetMapping("/c") public void c() { FN.apply(mapper); }
    @GetMapping("/d") public void d() { Runnable r = () -> mapper.touch(5); r.run(); }
    @GetMapping("/e") public void e() { ref.run(); }
}
