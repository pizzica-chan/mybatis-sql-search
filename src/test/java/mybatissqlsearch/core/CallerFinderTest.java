package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 文を呼び出している Java のコードを探す処理を確かめる。 */
class CallerFinderTest {

    @TempDir
    Path dir;

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
            + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n";

    private void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    private static SqlStatement get(LoadResult r, String fullId) {
        return r.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private static List<String> where(SqlStatement s) {
        return s.callers().stream().map(c -> c.relativePath().replace('\\', '/') + ":" + c.line() + " " + c.method())
                .toList();
    }

    @Test
    void findsCallsThroughMapperTypesAndStatementIds() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<select id=\"findById\">SELECT * FROM users WHERE id = #{id}</select>"
                + "<select id=\"findAll\">SELECT * FROM users</select>"
                + "<insert id=\"insert\">INSERT INTO users (id) VALUES (#{id})</insert>"
                + "<delete id=\"delete\">DELETE FROM users WHERE id = #{id}</delete>"
                + "<select id=\"unused\">SELECT 1 FROM users</select></mapper>");
        write("b/UserMapper.xml", HEAD + "<mapper namespace=\"b.UserMapper\">"
                + "<select id=\"findById\">SELECT * FROM b_users WHERE id = #{id}</select></mapper>");
        write("a/OrderMapper.xml", HEAD + "<mapper namespace=\"a.OrderMapper\">"
                + "<select id=\"find\">SELECT * FROM orders</select></mapper>");
        write("a/UserService.java", """
                package a;

                import org.apache.ibatis.session.SqlSession;

                public class UserService extends BaseService {
                    private final UserMapper userMapper;
                    private final OtherService other = new OtherService();

                    UserService(UserMapper userMapper) {
                        this.userMapper = userMapper;
                    }

                    Object byId(long id) {
                        return userMapper.findById(id);
                    }

                    void save(SqlSession session, Object u) {
                        var m = session.getMapper(UserMapper.class);
                        m.insert(u);
                        session.getMapper(UserMapper.class).delete(1);
                        session.selectList("a.UserMapper.findAll");
                        other.findById(1);
                        orderMapper.find();
                    }
                }
                """);
        write("c/BService.java", """
                package c;

                import b.UserMapper;

                class BService {
                    UserMapper mapper;

                    Object get() {
                        return this.mapper.findById(2);
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);

        assertEquals(List.of("a/UserService.java:14 UserService.byId"), where(get(r, "a.UserMapper.findById")));
        assertEquals(List.of("a/UserService.java:19 UserService.save"), where(get(r, "a.UserMapper.insert")));
        assertEquals(List.of("a/UserService.java:20 UserService.save"), where(get(r, "a.UserMapper.delete")));
        assertEquals(List.of("a/UserService.java:21 UserService.save"), where(get(r, "a.UserMapper.findAll")));
        // 親クラスのフィールドは見えないので、orderMapper という名前から OrderMapper と推定する
        assertEquals(List.of("a/UserService.java:23 UserService.save"), where(get(r, "a.OrderMapper.find")));
        // 同じ単純名の mapper は import で区別する。OtherService の findById は数えない
        assertEquals(List.of("c/BService.java:9 BService.get"), where(get(r, "b.UserMapper.findById")));
        Caller c = get(r, "b.UserMapper.findById").callers().get(0);
        assertEquals("return this.mapper.findById(2);", c.code());

        assertTrue(get(r, "a.UserMapper.unused").callers().isEmpty());
        SearchQuery notCalled = SearchQuery.compile("called:no", new SearchQuery.Options(SearchQuery.Mode.ALL,
                false, false, false, Set.of("SELECT", "INSERT", "UPDATE", "DELETE")));
        assertEquals(List.of("a.UserMapper.unused"),
                r.statements().stream().filter(notCalled::matches).map(SqlStatement::fullId).toList());
    }

    @Test
    void methodReferencesBeansAndSameNamedClasses() throws Exception {
        write("a/ItemMapper.xml", HEAD + "<mapper namespace=\"a.ItemMapper\">"
                + "<select id=\"findById\">SELECT * FROM items WHERE id = #{id}</select>"
                + "<select id=\"count\">SELECT COUNT(*) FROM items</select>"
                + "<select id=\"toDto\">SELECT 1 FROM items</select></mapper>");
        write("a/ItemService.java", """
                package a;

                import java.util.List;

                class ItemService {
                    ItemMapper itemMapper;

                    List<Object> all(List<Long> ids, org.springframework.context.ApplicationContext ctx) {
                        var m = ctx.getBean(ItemMapper.class);
                        m.count();
                        return ids.stream().map(itemMapper::findById).toList();
                    }
                }
                """);
        // MapStruct などの、同じ単純名のほかのクラスを import していれば、mapper の呼び出しとして数えない
        write("b/Converter.java", """
                package b;

                import org.example.dto.ItemMapper;

                class Converter {
                    ItemMapper itemMapper;

                    Object convert(Object e) {
                        return itemMapper.toDto(e);
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(List.of("a/ItemService.java:11 ItemService.all"), where(get(r, "a.ItemMapper.findById")));
        assertEquals(List.of("a/ItemService.java:10 ItemService.all"), where(get(r, "a.ItemMapper.count")));
        assertTrue(get(r, "a.ItemMapper.toDto").callers().isEmpty(), where(get(r, "a.ItemMapper.toDto")).toString());
    }

    /** MyBatis は継承したメソッドの文を、継承したインターフェースの namespace でも登録する。 */
    @Test
    void callsThroughSubInterfacesReachTheInheritedStatement() throws Exception {
        write("base/BaseMapper.java", """
                package base;

                import org.apache.ibatis.annotations.Select;

                public interface BaseMapper<T> {
                    @Select("SELECT COUNT(*) FROM t")
                    long count();
                }
                """);
        write("a/UserMapper.java", """
                package a;

                import base.BaseMapper;

                public interface UserMapper extends BaseMapper<Object> {
                }
                """);
        write("a/AdminMapper.java", """
                package a;

                public interface AdminMapper extends UserMapper {
                }
                """);
        write("a/UserService.java", """
                package a;

                class UserService {
                    UserMapper userMapper;
                    AdminMapper adminMapper;

                    long total(org.apache.ibatis.session.SqlSession session) {
                        return userMapper.count() + adminMapper.count() + session.<Long>selectOne("a.UserMapper.count");
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(List.of("a/UserService.java:8 UserService.total"), where(get(r, "base.BaseMapper.count")));
    }
}
