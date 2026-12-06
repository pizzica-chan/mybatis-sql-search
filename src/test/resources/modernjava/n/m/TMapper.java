package n.m;
import org.apache.ibatis.annotations.Mapper;
@Mapper
public interface TMapper {
    int touch(long id);
    default int touchTwice(long id) { touch(id); return touch(id); }
}
