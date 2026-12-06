package p.d;

import org.mybatis.dynamic.sql.util.mybatis3.CommonCountMapper;
import org.mybatis.dynamic.sql.util.mybatis3.MyBatis3Utils;

// MyBatis Generator の MyBatis3DynamicSql で作る mapper。count(SelectStatementProvider) は CommonCountMapper の文
public interface CountMapper extends CommonCountMapper {
    @org.apache.ibatis.annotations.Select("SELECT 1 FROM counts")
    int one();

    default long count(CountDSLCompleter completer) {
        return MyBatis3Utils.countFrom(this::count, counts, completer);
    }
}
