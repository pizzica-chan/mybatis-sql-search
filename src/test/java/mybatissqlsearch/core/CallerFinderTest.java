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
    void nestedSelectsAddTheCallersOfTheStatementsThatRunThem() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<resultMap id=\"base\" type=\"map\">"
                + "<association property=\"dept\" column=\"dept_id\" select=\"b.DeptMapper.findDept\"/></resultMap>"
                + "<resultMap id=\"full\" type=\"map\" extends=\"base\">"
                + "<collection property=\"orders\" resultMap=\"orderMap\"/></resultMap>"
                + "<resultMap id=\"orderMap\" type=\"map\">"
                + "<discriminator javaType=\"int\" column=\"kind\"><case value=\"1\" resultType=\"map\">"
                + "<association property=\"x\" select=\"findExtra\"/></case></discriminator></resultMap>"
                + "<select id=\"findFull\" resultMap=\"full\">SELECT * FROM users</select>"
                + "<select id=\"findExtra\">SELECT * FROM extras</select>"
                + "<select id=\"broken\" resultMap=\"bad\">SELECT * FROM users</select>"
                + "<resultMap id=\"bad\" type=\"map\"><association property=\"y\" select=\"missing\"/></resultMap>"
                + "</mapper>");
        write("b/DeptMapper.xml", HEAD + "<mapper namespace=\"b.DeptMapper\">"
                + "<select id=\"findDept\">SELECT * FROM depts</select></mapper>");
        write("a/OrderMapper.java", """
                package a;

                import org.apache.ibatis.annotations.Many;
                import org.apache.ibatis.annotations.Result;
                import org.apache.ibatis.annotations.Results;
                import org.apache.ibatis.annotations.Select;

                public interface OrderMapper {
                    @Select("SELECT * FROM orders")
                    @Results({@Result(property = "users", column = "id", many = @Many(select = "a.UserMapper.findFull"))})
                    Object findOrders();
                }
                """);
        write("a/UserService.java", """
                package a;

                class UserService {
                    private UserMapper userMapper;
                    private OrderMapper orderMapper;

                    Object full() {
                        return userMapper.findFull();
                    }

                    Object orders() {
                        return orderMapper.findOrders();
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        // extends した resultMap、resultMap 属性で入れ子にした resultMap、discriminator の case の中の select をたどる。
        // OrderMapper.findOrders の @Many が UserMapper.findFull を、findFull が findDept と findExtra を実行する
        List<String> dept = get(r, "b.DeptMapper.findDept").callers().stream()
                .map(c -> c.method() + " via " + c.via()).toList();
        assertEquals(List.of("UserService.full via a.UserMapper.findFull", "UserService.orders via a.OrderMapper.findOrders"),
                dept);
        assertEquals(2, get(r, "a.UserMapper.findExtra").callers().size());
        assertEquals(List.of("UserService.full via ", "UserService.orders via a.OrderMapper.findOrders"),
                get(r, "a.UserMapper.findFull").callers().stream().map(c -> c.method() + " via " + c.via()).toList());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("resultMap の select に書いた文が見つかりません: a.UserMapper.missing")),
                r.warnings().toString());
    }

    @Test
    void nestedSelectsInConstructorsAndNamedAnnotationResultMaps() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<resultMap id=\"ctor\" type=\"map\"><constructor>"
                + "<idArg column=\"id\" javaType=\"int\"/>"
                + "<arg column=\"dept_id\" javaType=\"map\" select=\"findDept\"/></constructor></resultMap>"
                + "<select id=\"findWithDept\" resultMap=\"ctor\">SELECT * FROM users</select>"
                + "<select id=\"findDept\">SELECT * FROM depts</select>"
                + "<select id=\"findTag\">SELECT * FROM tags</select>"
                + "<select id=\"findNote\">SELECT * FROM notes</select>"
                + "<select id=\"findMemo\">SELECT * FROM memos</select>"
                + "</mapper>");
        write("a/ItemMapper.java", """
                package a;

                import org.apache.ibatis.annotations.*;

                public interface ItemMapper {
                    @Select("SELECT * FROM items WHERE id = #{id}")
                    @Results(id = "itemMap", value = {
                        @Result(property = "tag", column = "tag_id", one = @One(select = "a.UserMapper.findTag"))})
                    Object findItem(int id);

                    @Select("SELECT * FROM items")
                    @ResultMap("itemMap")
                    Object findItems();

                    @Select("SELECT * FROM items")
                    @ConstructorArgs({@Arg(column = "note_id", javaType = Object.class, select = "a.UserMapper.findNote")})
                    Object findWithNote();

                    @Select("SELECT * FROM items")
                    @Results(value = {@Result(property = "m", column = "memo_id", one = @One(select = "a.UserMapper.findMemo"))},
                        id = "lateMap")
                    Object findLate();

                    @Select("SELECT * FROM items")
                    @ResultMap("lateMap")
                    Object findLates();

                    @Select("SELECT * FROM items")
                    @Results({@Result(property = "users", column = "id", many = @Many(resultMap = "a.UserMapper.ctor"))})
                    Object findWithUsers();
                }
                """);
        write("a/ItemService.java", """
                package a;

                class ItemService {
                    private UserMapper userMapper;
                    private ItemMapper itemMapper;

                    void run() {
                        userMapper.findWithDept();
                        itemMapper.findItems();
                        itemMapper.findWithNote();
                        itemMapper.findLates();
                        itemMapper.findWithUsers();
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        // constructor の arg に書いた select と、@ConstructorArgs の @Arg に書いた select
        // @Many(resultMap = ...) で使う resultMap の中の select も実行する
        assertEquals(List.of("a/ItemService.java:8 ItemService.run", "a/ItemService.java:12 ItemService.run"),
                where(get(r, "a.UserMapper.findDept")));
        assertEquals(List.of("a/ItemService.java:10 ItemService.run"), where(get(r, "a.UserMapper.findNote")));
        // @Results(id = ...) で名前を付けた resultMap を、ほかのメソッドの @ResultMap から使う
        assertEquals(List.of("a/ItemService.java:9 ItemService.run"), where(get(r, "a.UserMapper.findTag")));
        // id を value のあとに書いた @Results
        assertEquals(List.of("a/ItemService.java:11 ItemService.run"), where(get(r, "a.UserMapper.findMemo")));
    }

    @Test
    void genericGettersOfTheSameClassUseTheClassArgument() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<select id=\"findById\">SELECT * FROM users WHERE id = #{id}</select></mapper>");
        write("a/BaseDao.java", """
                package a;

                class BaseDao {
                    private Object session;

                    void find() {
                        getMapper(UserMapper.class).findById(1);
                    }

                    <T> T getMapper(Class<T> type) {
                        return null;
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(List.of("a/BaseDao.java:7 BaseDao.find"), where(get(r, "a.UserMapper.findById")));
    }

    @Test
    void findsCallsFromLambdaParametersWithoutTypes() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<select id=\"findById\">SELECT * FROM users WHERE id = #{id}</select></mapper>");
        write("a/Shards.java", """
                package a;

                import java.util.List;

                class Shards {
                    private List<UserMapper> mappers;

                    void each() {
                        mappers.forEach(m -> m.findById(1));
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(List.of("a/Shards.java:9 Shards.each"), where(get(r, "a.UserMapper.findById")));
    }

    @Test
    void findsCallsOnMappersReturnedByMethodsOfTheSameClass() throws Exception {
        write("a/UserMapper.xml", HEAD + "<mapper namespace=\"a.UserMapper\">"
                + "<select id=\"findById\">SELECT * FROM users WHERE id = #{id}</select></mapper>");
        write("a/UserDao.java", """
                package a;

                class UserDao {
                    private Object session;

                    void find() {
                        getMapper().findById(1);
                        this.getMapper().findById(2);
                        getMapper(1).findById(3);
                    }

                    private UserMapper getMapper() {
                        return null;
                    }

                    private Other getMapper(int n) {
                        return null;
                    }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(List.of("a/UserDao.java:7 UserDao.find", "a/UserDao.java:8 UserDao.find"),
                where(get(r, "a.UserMapper.findById")));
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
