package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 入れ子の mapper インターフェース（namespace は Outer$InnerMapper）、import せずに完全な名前で書いたアノテーション、
 * テーブル名を ${table} で受け取る文を、検索と呼び出し元から漏らさないかを確かめる
 */
class NestedAndDynamicTest {

    @TempDir
    Path dir;

    private LoadResult result;

    private void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void setUp() throws Exception {
        write("x/m/Outer.java", """
                package x.m;

                import org.apache.ibatis.annotations.Select;

                public class Outer {
                    public interface InnerMapper {
                        @Select("SELECT * FROM inner_t")
                        java.util.List<Object> list();
                    }
                }
                """);
        write("x/m/FqnMapper.java", """
                package x.m;

                public interface FqnMapper {
                    @org.apache.ibatis.annotations.Select("SELECT * FROM fqn_t")
                    @org.apache.ibatis.annotations.Results({
                        @org.apache.ibatis.annotations.Result(property = "d", column = "id",
                            one = @org.apache.ibatis.annotations.One(select = "detail"))
                    })
                    java.util.List<Object> all();

                    @org.apache.ibatis.annotations.Select("SELECT * FROM fqn_detail WHERE id = #{id}")
                    Object detail(long id);
                }
                """);
        write("x/m/Dyn.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="x.m.DynMapper">
                  <select id="byTable" resultType="map">SELECT * FROM ${table} WHERE id = #{id}</select>
                  <delete id="purge">DELETE FROM ${schema}.logs</delete>
                </mapper>
                """);
        write("x/m/DynMapper.java", """
                package x.m;

                import org.apache.ibatis.annotations.Param;

                public interface DynMapper {
                    java.util.List<Object> byTable(@Param("table") String table, @Param("id") long id);
                    int purge(@Param("schema") String schema);
                }
                """);
        write("x/s/Svc.java", """
                package x.s;

                import x.m.DynMapper;
                import x.m.FqnMapper;
                import x.m.Outer;

                public class Svc {
                    private Outer.InnerMapper inner;
                    private DynMapper dyn;
                    private FqnMapper fqn;

                    public Object e() { return fqn.all(); }

                    public Object a() { return inner.list(); }
                    public Object b() { return dyn.byTable("sales", 1); }
                    public Object c(boolean old) { return dyn.byTable(old ? "sales_archive" : "sales", 1); }
                    public int d() { return dyn.purge("audit"); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
    }

    private SqlStatement get(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private List<String> search(String text) {
        SearchQuery q = SearchQuery.compile(text, new SearchQuery.Options(SearchQuery.Mode.ALL, false, false, false,
                Set.of("SELECT", "INSERT", "UPDATE", "DELETE")));
        return result.statements().stream().filter(q::matches).map(SqlStatement::id).sorted().toList();
    }

    @Test
    void nestedMapperInterfacesHaveCallers() throws Exception {
        assertEquals(List.of("Svc.a"), get("x.m.Outer$InnerMapper.list").callers().stream().map(c -> c.method()).toList());
        CallGraph g = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
        assertEquals(1, g.callsTo("x.m.Outer$InnerMapper", "list").size());
    }

    @Test
    void fullyQualifiedAnnotationsAreRead() {
        assertEquals("fqn_t(R)", get("x.m.FqnMapper.all").tables());
        // @One(select = "detail") を完全な名前で書いても、all を呼ぶメソッドを detail の呼び出し元に数える
        assertEquals(List.of("Svc.e via x.m.FqnMapper.all"), get("x.m.FqnMapper.detail").callers().stream()
                .map(c -> c.method() + " via " + c.via()).toList());
    }

    @Test
    void tablesGivenByCallersMatchTableFilters() {
        assertEquals(List.of("byTable"), search("table:sales"));
        assertEquals(List.of("byTable"), search("select:sales_archive"));
        assertEquals(List.of("purge"), search("delete:audit.logs"));
        assertEquals(List.of("purge"), search("table:logs"));
        assertEquals(List.of(), search("update:sales"));
    }
}
