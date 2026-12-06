package p.s;

import java.util.List;
import p.m.ItemMapper;
import p.m.OrderMapper;
import p.m.UserMapper;
import org.apache.ibatis.session.SqlSession;
import org.springframework.jdbc.core.JdbcTemplate;

public class Svc {
    private UserMapper userMapper;
    private OrderMapper orderMapper;
    private ItemMapper itemMapper;
    private SqlSession session;
    private JdbcTemplate jdbcTemplate;

    public void a(List<Long> ids) {
        userMapper.selectById(1L);
        userMapper.findActive();
        orderMapper.insert(null);
        ids.forEach(userMapper::deleteById);
        userMapper.toString();
        itemMapper.findGone(1L);
        itemMapper.touchAll();
        itemMapper.all();
        itemMapper.flush();
        session.selectList("com.legacy.LegacyMapper.find");
        session.selectList("p.m.ItemMapper.nope");
        session.selectList("p.m.ItemMapper.all");
        jdbcTemplate.update("UPDATE a.b SET x = 1");
    }
}
