package x.dao;
import java.util.List;
import org.apache.ibatis.session.SqlSession;
public abstract class BaseDao {
    protected SqlSession session;
    private final String namespace;
    protected BaseDao(Class<?> mapper) { this.namespace = mapper.getName(); }
    protected <E> List<E> list(String id, Object p) { return session.selectList(namespace + "." + id, p); }
}
