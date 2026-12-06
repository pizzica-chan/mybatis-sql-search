package x.m;
import org.apache.ibatis.annotations.Select;
public interface BMapper { @Select("SELECT * FROM b_t") Object all(); }
