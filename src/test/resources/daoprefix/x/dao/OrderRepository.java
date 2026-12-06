package x.dao;

import java.util.List;

/** OrderDao を包んだメソッド。namespace は OrderDao のもの */
public class OrderRepository {
    private OrderDao orderDao;

    public <E> List<E> find(String id) {
        return orderDao.list(id, null);
    }
}
