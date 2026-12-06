package x.dao;
import x.m.ItemMapper;
public class ItemDao extends HelperDao {
    @Override protected String namespace() { return ItemMapper.class.getName(); }
}
