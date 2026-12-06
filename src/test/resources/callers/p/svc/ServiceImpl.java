package p.svc;
import p.mapper.BaseMapper;
/** MyBatis-Plus の ServiceImpl をまねた、mapper の型を型引数で受け取る親クラス */
public class ServiceImpl<M extends BaseMapper<T>, T> {
    protected M baseMapper;
    public M getBaseMapper() { return baseMapper; }
}
