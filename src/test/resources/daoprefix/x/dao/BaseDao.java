package x.dao;

import java.util.List;
import org.apache.ibatis.session.SqlSession;

/** namespace をコンストラクターで受け取り、id の前に付けて SqlSession に渡す */
public abstract class BaseDao {
    private final SqlSession session;
    private final String namespace;

    protected BaseDao(SqlSession session, String namespace) {
        this.session = session;
        this.namespace = namespace;
    }

    public <E> List<E> list(String id, Object param) {
        return session.selectList(namespace + "." + id, param);
    }

    /** 同じ DAO の list を通して呼ぶ */
    public <E> List<E> listAll(String id) {
        return list(id, null);
    }
}
