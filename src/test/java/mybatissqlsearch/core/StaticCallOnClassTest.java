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
 * 親クラスの型引数に mapper を書いたクラス（ServiceImpl&lt;UserMapper, User&gt;）で、クラスの名前から static メソッドを
 * 呼ぶ所（JeecgBoot の ResourceUtil.queryManyDictByKeys(...)）を、型引数の mapper の呼び出しにしないことを確かめる
 */
class StaticCallOnClassTest {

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
                  <select id="valueOf" resultType="long">SELECT id FROM users</select>
                </mapper>
                """);
        write("m/UserMapper.java", "package m; public interface UserMapper { Object findAll(); Object valueOf(int v); }");
        write("u/ResourceUtil.java", "package u; public class ResourceUtil { public static Object findAll() { return null; } }");
        write("s/Helper.java", "package s; public class Helper { public static Object findAll() { return null; } }");
        write("s/UserServiceImpl.java", """
                package s;
                import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
                import m.UserMapper;
                import u.ResourceUtil;
                public class UserServiceImpl extends ServiceImpl<UserMapper, Object> {
                    static class Local { static Object findAll() { return null; } }
                    public Object base() { return baseMapper.findAll(); }
                    public Object imported() { return ResourceUtil.findAll(); }
                    public Object samePackage() { return Helper.findAll(); }
                    public Object nested() { return Local.findAll(); }
                    public Object javaLang() { return String.valueOf(1); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static List<String> callers(String id) {
        SqlStatement s = result.statements().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
        return s.callers().stream().map(c -> c.method()).toList();
    }

    @Test
    void staticCallsOnClassesAreNotTheMapperOfTheTypeArgument() {
        // 親クラス（フォルダの外の ServiceImpl）のフィールドの baseMapper は、型引数の UserMapper の呼び出しにする
        assertEquals(List.of("UserServiceImpl.base"), callers("findAll"));
        assertEquals(List.of(), callers("valueOf"));
        assertEquals(List.of(), graph.callsTo("m.UserMapper", "findAll").stream()
                .map(c -> graph.method(c.from()).displayName()).filter(n -> !n.equals("UserServiceImpl.base")).toList());
        assertEquals(List.of(), graph.callsTo("m.UserMapper", "valueOf"));
    }
}
