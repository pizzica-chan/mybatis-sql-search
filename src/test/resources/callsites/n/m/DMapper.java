package n.m;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.SelectProvider;
import org.mybatis.dynamic.sql.select.render.SelectStatementProvider;
import org.mybatis.dynamic.sql.util.SqlProviderAdapter;
import org.mybatis.dynamic.sql.util.mybatis3.MyBatis3Utils;

// MyBatis Generator の MyBatis3DynamicSql で作る mapper の形
@Mapper
public interface DMapper {
    @SelectProvider(type = SqlProviderAdapter.class, method = "select")
    List<String> selectMany(SelectStatementProvider selectStatement);

    default List<String> select(SelectDSLCompleter completer) {
        return MyBatis3Utils.selectList(this::selectMany, selectList, d, completer);
    }
}
