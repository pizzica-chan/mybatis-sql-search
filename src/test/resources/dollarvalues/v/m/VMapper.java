package v.m;
import org.apache.ibatis.annotations.*;
import java.util.Map;
public interface VMapper {
    @Select("SELECT * FROM ${table} WHERE id = #{id}")
    Map<String, Object> byTable(@Param("table") String table, @Param("id") long id);
    @Select("SELECT * FROM ${q.table} ORDER BY ${q.sort}")
    Map<String, Object> byQuery(@Param("q") Query q);
    @Select("SELECT * FROM ${t}")
    Map<String, Object> byMap(Map<String, Object> params);
}
