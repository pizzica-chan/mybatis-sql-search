package x.dao;

import org.apache.ibatis.session.SqlSession;

/** namespace を子クラスのメソッドで決める */
public abstract class AbstractDao {
    protected SqlSession session;

    protected abstract String namespace();

    public Object one(String id, Object param) {
        return session.selectOne(namespace() + "." + id, param);
    }
}
