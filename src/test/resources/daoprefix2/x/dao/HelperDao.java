package x.dao;
import java.util.List;
import org.apache.ibatis.session.SqlSession;
public abstract class HelperDao {
    protected SqlSession session;
    protected abstract String namespace();
    private String statement(String id) { return namespace() + "." + id; }
    public <E> List<E> all(String id) { return session.selectList(statement(id)); }
}
