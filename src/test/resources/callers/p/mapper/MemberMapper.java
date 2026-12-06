package p.mapper;
import java.util.List;
import java.util.Map;
public interface MemberMapper extends BaseMapper<Object> {
    Object findById(long id);
    int insert(Object m);
    int update(Object m);
    List<Object> search(Object c);
    List<Object> searchByMap(Map<String, Object> p);
    int insertTags(Object m);
    /** default メソッドから同じ mapper の文を呼ぶ */
    default int upsert(Object m) {
        return update(m) == 0 ? insert(m) : 1;
    }
    default Object findTwice(long id) {
        findById(id);
        return this.findById(id);
    }
}
