package x.s;
import x.dao.ItemDao;
import x.dao.Jdbc;
public class Service {
    private ItemDao itemDao;
    private Jdbc jdbc;
    public Object a() { return itemDao.all("findAll"); }
    public Object b() { return jdbc.purge("findAll"); }
}
