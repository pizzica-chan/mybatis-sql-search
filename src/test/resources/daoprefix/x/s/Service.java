package x.s;

import x.dao.BaseDao;
import x.dao.CommonDao;
import x.dao.ItemDao;
import x.dao.OrderDao;
import x.dao.OrderRepository;
import x.dao.UserDao;

public class Service {
    private OrderDao orderDao;
    private ItemDao itemDao;
    private UserDao userDao;
    private BaseDao anyDao;
    private CommonDao commonDao;
    private OrderRepository orderRepository;

    public Object a() { return orderDao.list("findByUser", 1); }
    public Object b() { return itemDao.list("findByUser", 1); }
    public Object c() { return userDao.one("findByUser", 1); }
    public Object d() { return anyDao.list("findAll", null); }
    public Object e() { return commonDao.byPath("OrderMapper.findAll"); }
    public Object f() { return commonDao.bySetter("findByUser"); }
    public Object g() { return orderRepository.find("findAll"); }
    public Object h() { return orderDao.listAll("findAll"); }
}
