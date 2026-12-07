package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 小文字で始まるクラスの名前（JeecgBoot の oConvertUtils）から呼ぶ static メソッドと定数を、呼び出し元、Provider の SQL、
 * ${...} の値、呼び出しの木のどれでも読むことと、enum の中で enum の名前を付けずに書いた定数（MINISTER.getName()）からの
 * 呼び出しを呼び出しの木に入れることを確かめる
 */
class LowercaseClassNameTest {

    @TempDir
    static Path dir;
    private static LoadResult result;
    private static CallGraph graph;

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        write("m/UserMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.UserMapper">
                  <select id="findAll" resultType="long">SELECT id FROM users</select>
                  <update id="run">${sql}</update>
                </mapper>
                """);
        write("m/UserMapper.java", """
                package m;
                import java.util.List;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.annotations.SelectProvider;
                public interface UserMapper {
                    Object findAll();
                    int run(@Param("sql") String sql);
                    @SelectProvider(type = u.ItemProvider.class, method = "list") List<Object> list();
                }
                """);
        write("u/mappers.java", """
                package u;
                public class mappers {
                    private static m.UserMapper user;
                    public static m.UserMapper user() { return user; }
                }
                """);
        write("u/sqlConsts.java", "package u; public class sqlConsts { public static final String PURGE = \"DELETE FROM purge_t\"; }");
        write("u/sqlUtils.java", "package u; public class sqlUtils { public static String selectAll(String t) { return \"SELECT * FROM \" + t; } }");
        write("u/oConvertUtils.java", "package u; public class oConvertUtils { public static Object findAll() { return null; } }");
        write("u/ItemProvider.java", "package u; public class ItemProvider { public String list() { return sqlUtils.selectAll(\"lower_t\"); } }");
        write("u/Level.java", """
                package u;
                public enum Level {
                    LOW("l"), HIGH("h");
                    private final String label;
                    Level(String label) { this.label = label; }
                    public String getLabel() { return label; }
                    public static String all() { return LOW.getLabel() + HIGH.getLabel(); }
                }
                """);
        write("s/Svc.java", """
                package s;
                import m.UserMapper;
                import u.mappers;
                import u.sqlConsts;
                public class Svc {
                    private UserMapper userMapper;
                    public Object viaLower() { return mappers.user().findAll(); }
                    public int purge() { return userMapper.run(sqlConsts.PURGE); }
                }
                """);
        write("s/UserServiceImpl.java", """
                package s;
                import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
                import m.UserMapper;
                import u.oConvertUtils;
                public class UserServiceImpl extends ServiceImpl<UserMapper, Object> {
                    public Object util() { return oConvertUtils.findAll(); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement get(String id) {
        return result.statements().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
    }

    private static List<String> graphCallers(String type, String method) {
        return graph.callsTo(type, method).stream().map(c -> graph.method(c.from()).displayName()).toList();
    }

    @Test
    void callersThroughLowercaseClassNames() {
        // oConvertUtils.findAll() は、親クラスの型引数の UserMapper の呼び出しではない
        assertEquals(List.of("Svc.viaLower"), get("findAll").callers().stream().map(c -> c.method()).toList());
    }

    @Test
    void sqlBuiltWithLowercaseClassNames() {
        assertEquals("SELECT * FROM lower_t", get("list").plainSql());
        assertEquals("purge_t(D)", get("run").tables());
    }

    @Test
    void callGraphThroughLowercaseClassNamesAndEnumConstants() {
        assertEquals(List.of("UserServiceImpl.util"), graphCallers("u.oConvertUtils", "findAll"));
        assertEquals(List.of("Level.all"), graphCallers("u.Level", "getLabel"));
    }
}
