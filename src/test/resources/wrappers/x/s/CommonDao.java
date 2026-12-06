package x.s;

import java.util.List;
import org.apache.ibatis.session.SqlSession;

/** 文の id を引数で受け取って SqlSession に渡す、共通の DAO */
public class CommonDao {
    private SqlSession session;

    public <T> List<T> list(String sqlId, Object p) { return session.selectList(sqlId, p); }

    public <T> T find(String sqlId, Object p) { return session.selectOne(sqlId, p); }

    /** 文の id が 2 つ目の引数 */
    public int exec(Object p, String sqlId) { return session.insert(sqlId, p); }

    /** 同じ働きのメソッドを呼ぶ */
    public long count(String sqlId) { return find(sqlId, null); }

    /** 文の id ではない文字列を受け取るメソッド */
    public String label(String text, Object p) { return text + p; }
}
