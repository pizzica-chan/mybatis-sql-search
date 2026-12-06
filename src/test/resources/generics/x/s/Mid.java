package x.s;
import x.m.BaseMapper;
public abstract class Mid<M extends BaseMapper<Object>> extends AbstractCrudService<Object, M> {
    long total() { return mapper.count(); }
}
