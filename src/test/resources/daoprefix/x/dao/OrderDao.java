package x.dao;

import org.apache.ibatis.session.SqlSession;

public class OrderDao extends BaseDao {
    public OrderDao(SqlSession session) {
        super(session, "x.m.OrderMapper");
    }
}
