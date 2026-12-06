package x.m;
import org.apache.ibatis.annotations.Select;
public interface AMapper { @Select("SELECT * FROM a_t") Object all(); }
