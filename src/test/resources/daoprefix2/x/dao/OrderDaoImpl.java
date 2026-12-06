package x.dao;
import java.util.List;
import x.m.OrderMapper;
public class OrderDaoImpl extends BaseDao implements OrderDao {
    public OrderDaoImpl() { super(OrderMapper.class); }
    @Override public List<Object> byUser(long u) { return list("findByUser", u); }
}
