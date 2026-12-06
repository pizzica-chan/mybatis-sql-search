package x.dao;

import java.util.List;
import org.apache.ibatis.session.SqlSession;

/** 定数の途中までの namespace と、setter で入れる namespace */
public class CommonDao {
    private static final String BASE = "x.m.";
    private SqlSession session;
    private String namespace;

    public void setNamespace(String namespace) {
        this.namespace = namespace;
    }

    public <E> List<E> byPath(String id) {
        return session.selectList(BASE + id);
    }

    public <E> List<E> bySetter(String id) {
        return session.selectList(namespace + "." + id);
    }
}
