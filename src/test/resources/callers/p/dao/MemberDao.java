package p.dao;

import java.util.Map;
import org.apache.ibatis.session.SqlSession;

/** SqlSession に文の id を文字列で渡す。mapper の名前は定数の中にだけ出てくる */
public class MemberDao {

    private static final String NS = "p.mapper.MemberMapper.";
    private static final String COUNT_BY = NS + "countBy";

    private SqlSession sqlSession;

    Object a() {
        return sqlSession.selectList(COUNT_BY, Map.of());                      // D1 定数
    }

    Object b(boolean dormant) {
        return sqlSession.selectList(dormant ? NS + "findDormant" : NS + "countBy");  // D2 条件演算子の両方
    }

    int c() {
        String id = NS + "updateStatus";
        return sqlSession.update(id, Map.of());                               // D3 ローカル変数
    }

    int d(String statement) {
        return sqlSession.delete(statement);                                  // N7 値の分からない引数
    }
}
