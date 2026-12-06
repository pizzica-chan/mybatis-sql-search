package p.dao;

import org.apache.ibatis.session.SqlSession;

/** namespace を省いた文の id で呼ぶ。このファイルには mapper の名前が出てこない */
public class ShortIdDao {

    private SqlSession sqlSession;

    int a() {
        return sqlSession.delete("purgeWithdrawn");     // D4 どの namespace にも 1 つしか無い id
    }

    Object b() {
        return sqlSession.selectList("findArchived");   // N8 2 つの namespace にある id（MyBatis はエラーにする）
    }
}
