package n.s;
import n.m.TMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.web.bind.annotation.*;

@RestController
public class Dao {
    private SqlSession s;
    private static final String NS = TMapper.class.getName() + ".";
    private Object one(String id) { return s.selectOne(NS + id); }
    private Object two(String id) { return s.selectOne(TMapper.class.getName() + "." + id); }
    private Object three(String id) { return s.selectOne(String.format("%s.%s", "n.m.TMapper", id)); }
    @GetMapping("/w1") public void w1() { one("raw"); }
    @GetMapping("/w2") public void w2() { two("raw"); }
    @GetMapping("/w3") public void w3() { three("raw"); }
}
