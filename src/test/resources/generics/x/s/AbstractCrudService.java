package x.s;
import x.m.BaseMapper;
public abstract class AbstractCrudService<T, M extends BaseMapper<T>> {
    protected M mapper;
    public T get(long id) { return mapper.findById(id); }   // any child: UserMapper/ItemMapper.findById
}
