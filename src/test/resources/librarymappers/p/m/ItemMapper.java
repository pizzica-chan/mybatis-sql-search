package p.m;

import org.apache.ibatis.annotations.Flush;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ItemMapper {
    @Select("SELECT * FROM items")
    java.util.List<Object> all();

    int findGone(long id);

    default int touchAll() { return all().size(); }

    @Flush
    java.util.List<org.apache.ibatis.executor.BatchResult> flush();
}
