package n.s;
import n.m.TMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.web.bind.annotation.*;

@RestController
public class Ids {
    private SqlSession session;
    private static final String NS = TMapper.class.getName();
    protected String namespace() { return "n.m.TMapper"; }

    @GetMapping("/i1") public void className() { session.selectOne(TMapper.class.getName() + ".raw"); }
    @GetMapping("/i2") public void format() { session.selectOne(String.format("%s.raw", "n.m.TMapper")); }
    @GetMapping("/i3") public void method() { session.selectOne(namespace() + ".raw"); }
    @GetMapping("/i4") public void constFromClass() { session.selectOne(NS + ".raw"); }
    @GetMapping("/i5") public void canonical() { session.selectOne(TMapper.class.getCanonicalName() + ".raw"); }
    @GetMapping("/i6") public void join() { session.selectOne(String.join(".", "n.m.TMapper", "raw")); }
    @GetMapping("/i7") public void builder() { session.selectOne(new StringBuilder("n.m.TMapper").append(".raw").toString()); }
    @GetMapping("/i9") public void nested() { session.selectOne(n.m.Outer.Inner.class.getName() + ".q"); }
    @GetMapping("/i10") public void nestedTypeName() { session.selectOne(n.m.Outer.Inner.class.getTypeName() + ".q"); }
    @GetMapping("/i11") public void nestedCanonical() { session.selectOne(n.m.Outer.Inner.class.getCanonicalName() + ".q"); }
    @GetMapping("/i8") public void simpleOnly() { session.selectOne("raw"); }
}
