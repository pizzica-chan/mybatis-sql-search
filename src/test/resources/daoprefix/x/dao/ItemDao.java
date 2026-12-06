package x.dao;

import org.apache.ibatis.session.SqlSession;
import x.m.ItemMapper;

public class ItemDao extends BaseDao {
    public ItemDao(SqlSession session) {
        super(session, ItemMapper.class.getName());
    }
}
