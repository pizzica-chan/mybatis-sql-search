package n.s;
import n.m.TMapper;
import java.util.concurrent.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class Lam2 {
    private TMapper mapper;
    private ExecutorService ex;
    private final Runnable job = () -> mapper.touch(6);
    private final Callable<Integer> call = () -> mapper.touch(7);
    @GetMapping("/f") public void f() { ex.submit(job); }
    @GetMapping("/g") public void g() throws Exception { getCall().call(); }
    private Callable<Integer> getCall() { return this.call; }
}
