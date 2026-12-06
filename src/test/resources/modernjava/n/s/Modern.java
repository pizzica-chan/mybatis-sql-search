package n.s;
import java.util.concurrent.CompletableFuture;
import n.m.TMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.web.bind.annotation.*;

@RestController
public class Modern {
    private final TMapper mapper;
    private final SqlSession session;
    private static final String NS = "n.m.TMapper.";
    public Modern(TMapper mapper, SqlSession session) { this.mapper = mapper; this.session = session; }

    sealed interface Shape permits Circle, Square {}
    record Circle(long r) implements Shape {}
    record Square(long s) implements Shape {}

    @GetMapping("/a")
    public void patternSwitch(Shape s) {
        switch (s) {
            case Circle(long r) when r > 0 -> mapper.touch(r);
            case Circle c -> mapper.touch(0);
            case Square sq -> mapper.touch(sq.s());
        }
    }
    @GetMapping("/b")
    public void recordPattern(Object o) {
        if (o instanceof Circle(var r)) { mapper.touch(r); }
    }
    @GetMapping("/c")
    public long yieldSwitch(int k) {
        return switch (k) {
            case 1 -> { mapper.touch(1); yield 1L; }
            default -> 0L;
        };
    }
    @GetMapping("/d")
    public void textBlock() {
        String s = """
            hello "quoted"
            """;
        mapper.touch(s.length());
    }
    @GetMapping("/e")
    public void async() {
        CompletableFuture.runAsync(() -> mapper.touch(5));
    }
    @GetMapping("/f")
    public void viaDefault() { mapper.touchTwice(1); }
    @GetMapping("/g")
    public void viaSession() { session.update(NS + "touch", 1L); }
    @GetMapping("/h")
    public void viaSessionLiteral() { session.selectOne("n.m.TMapper.raw"); }
    @GetMapping("/i")
    public void localVarType() { var m = mapper; m.touch(9); }
    @GetMapping("/j")
    public void unnamed() {
        try { mapper.touch(10); } catch (RuntimeException _) { }
    }
    @GetMapping("/k")
    public void forEachVar(java.util.List<TMapper> ms) { for (var m : ms) { m.touch(11); } }
    @GetMapping("/l")
    public void chainedVar() { var a = this.mapper; var b = a; b.touch(12); }
    @GetMapping("/m")
    public void underscoreLambda() { java.util.function.BiConsumer<Long, Long> f = (x, _) -> mapper.touch(x); String s = "a_b _ c"; }
}
