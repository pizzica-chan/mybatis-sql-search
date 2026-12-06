package n.s;
import n.m.TMapper;
import org.springframework.web.bind.annotation.*;

/** 型を宣言しない書き方の mapper の呼び出し */
@RestController
public class Exprs {
    private TMapper mapper;
    @GetMapping("/x1") public void ternary(boolean f) { (f ? mapper : null).touch(1); }
    @GetMapping("/x2") public void instanceOf(Object o) { if (o instanceof TMapper tm) { tm.touch(2); } }
    @GetMapping("/x3") public void array(TMapper[] ms) { ms[0].touch(3); }
    @GetMapping("/x4") public void varargs(TMapper... ms) { ms[1].touch(4); }
    @GetMapping("/x5") public void caseLabel(Object o) { switch (o) { case TMapper m -> m.touch(5); default -> { } } }
}
