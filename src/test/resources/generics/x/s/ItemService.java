package x.s;
import x.m.ItemMapper;
public class ItemService extends AbstractCrudService<Object, ItemMapper> {
    Object c() { return mapper.findById(2); }   // ItemMapper.findById
}
