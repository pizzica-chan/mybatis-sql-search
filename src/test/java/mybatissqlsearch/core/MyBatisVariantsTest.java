package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 同じ意味の文を、省略できる属性を省いたり、属性の順や書き方を変えたりして書いたときに、
 * このツールと実際の MyBatis（3.5.14）で SQL が同じになるかを確かめる。
 */
class MyBatisVariantsTest {

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
            + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n";

    @TempDir
    Path dir;

    private Map<String, Object> params;

    @BeforeEach
    void setUp() {
        params = new HashMap<>();
        params.put("id", 1);
        params.put("name", "a");
        params.put("status", "s");
        // このツールは foreach の中身を 1 回だけ展開するので、要素が 1 つのリストで比べる
        params.put("ids", List.of(1));
        params.put("v", 1);
    }

    private static final String VARIANTS = """
            <mapper namespace="m.V">
              <sql id="cols">id, name</sql>
              <sql id="limit" databaseId="mysql">LIMIT 10</sql>
              <sql id="limit" databaseId="oracle">FETCH FIRST 10 ROWS ONLY</sql>
              <sql id="limit">LIMIT 1</sql>
              <select id="trimBare">SELECT * FROM t <trim>WHERE id = #{id}</trim></select>
              <select id="foreachBare">SELECT * FROM t WHERE id IN (<foreach collection="ids" item="x">#{x} </foreach>)</select>
              <select id="foreachOrder">SELECT * FROM t WHERE id IN <foreach separator="," item="x" collection="ids" close=")" open="(">#{x}</foreach></select>
              <select id="foreachNoItem">SELECT * FROM t WHERE id IN <foreach collection="ids" index="i" open="(" separator="," close=")">#{ids[${i}]}</foreach></select>
              <insert id="keyAfter">INSERT INTO t (name) VALUES (#{name})<selectKey keyProperty="id" order="AFTER" resultType="int">SELECT LAST_INSERT_ID()</selectKey></insert>
              <update id="keyDefault"><selectKey keyProperty="v" resultType="int">SELECT 1</selectKey>UPDATE t SET v = #{v}</update>
              <select id="qualifiedRef">SELECT <include refid="m.V.cols"/> FROM t</select>
              <select id="singleQuote">SELECT * FROM t <where><if test='name != null and name != ""'>AND name = #{name}</if></where></select>
              <select id="commentInWhere">SELECT * FROM t <where><!-- 条件 --><if test="name != null">AND name = #{name}</if></where></select>
              <select id="includeInForeach">SELECT * FROM t WHERE <foreach collection="ids" item="x" separator=" OR ">id = #{x} <include refid="cols"/></foreach></select>
              <select id="lowerKeywords">select * from t <where><if test="name != null">and name = #{name}</if><if test="status != null">or status = #{status}</if></where></select>
              <select id="setLike"><![CDATA[SELECT * FROM t WHERE name <> #{name}]]></select>
              <select id="paramForms">SELECT * FROM t WHERE id = #{id, jdbcType=INTEGER, javaType=java.lang.Integer} AND name = #{name,typeHandler=org.apache.ibatis.type.StringTypeHandler}</select>
              <select id="whereCrlf">SELECT * FROM t <where>
                <if test="name != null">AND&#13;
                  name = #{name}</if></where></select>
              <select id="trimMulti">SELECT * FROM t <trim prefix="WHERE" prefixOverrides="AND|OR|NOT "><if test="name != null">NOT name = #{name}</if></trim></select>
              <select id="dbLimit" databaseId="mysql">SELECT * FROM t <include refid="limit"/></select>
              <select id="noDbLimit">SELECT * FROM t <include refid="limit"/></select>
            </mapper>
            """;

    @Test
    void optionalAttributesAndOtherFormsMatchMyBatis() throws Exception {
        Path xml = write("m/V.xml", HEAD + VARIANTS);
        LoadResult r = MapperScanner.load(dir, null);
        List<String> diffs = new ArrayList<>();
        // databaseId を設定しない MyBatis と、mysql を設定した MyBatis の両方で比べる
        Configuration plain = parse(xml, null);
        Configuration mysql = parse(xml, "mysql");
        for (SqlStatement s : r.statements()) {
            Configuration c = s.databaseId().isEmpty() ? plain : mysql;
            String expected = normalize(c.getMappedStatement(s.fullId()).getBoundSql(params).getSql());
            // #{ids[${i}]} のように、#{...} の中に ${...} を書いたものも 1 つの ? にする
            String ours = normalize(s.plainSql().replaceAll("#\\{([^{}]|\\$\\{[^}]*})*}", "?"));
            if (!expected.equals(ours)) {
                diffs.add(s.id() + "\n  MyBatis: " + expected + "\n  ここ   : " + ours);
            }
        }
        report("variants", "違い:\n" + String.join("\n", diffs) + "\n警告:\n" + String.join("\n", r.warnings()));
        assertTrue(diffs.isEmpty(), String.join("\n", diffs));
    }

    @Test
    void annotationFormsAreRead() throws Exception {
        write("p/Q.java", """
                package p;

                public interface Q {
                    String BASE = "SELECT * FROM t";
                    int LIMIT = 10;

                    interface User {
                        String FIND = "SELECT * FROM users";
                    }
                }
                """);
        write("p/Base.java", """
                package p;

                public interface Base {
                    String COLS = "id, name";
                }
                """);
        write("p/M.java", """
                package p;

                import static p.Q.BASE;

                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.annotations.SelectProvider;

                public interface M extends Base {
                    @Select(value = "SELECT * FROM t WHERE id = #{id}")
                    Object named(int id);

                    @Select(value = {"SELECT *", "FROM t"})
                    Object namedArray();

                    @org.apache.ibatis.annotations.Select("SELECT 1 FROM t")
                    Object qualified();

                    @Select(value = "SELECT * FROM t LIMIT 1", databaseId = "mysql")
                    @Select(value = "SELECT * FROM t FETCH FIRST 1 ROWS ONLY", databaseId = "db2")
                    Object repeated();

                    @Select.List({@Select(value = "SELECT * FROM t LIMIT 2", databaseId = "mysql"),
                            @Select("SELECT * FROM t")})
                    Object listed();

                    @Select("SELECT * FROM t\\nWHERE name = 'a\\"b'\\tAND id = #{id}")
                    Object escapes(int id);

                    @Select(\"\"\"
                            SELECT * FROM t \\
                            WHERE id = #{id}\\s
                            \"\"\")
                    Object textBlockEscapes(int id);

                    @Select(BASE + " WHERE id = #{id}")
                    Object staticImport(int id);

                    @Select(Q.User.FIND)
                    Object nested();

                    @Select("SELECT " + COLS + " FROM t")
                    Object inherited();

                    @Select(Q.BASE + " LIMIT " + Q.LIMIT)
                    Object number();

                    @Select(value = "SELECT * FROM t", affectData = false)
                    Object otherMembers();

                    @SelectProvider(R.class)
                    Object resolved();

                    @SelectProvider(type = S.class)
                    Object plain();

                    @SelectProvider(type = T.class, method = "inParent")
                    Object fromParent();
                }
                """);
        write("p/R.java", """
                package p;

                import org.apache.ibatis.builder.annotation.ProviderMethodResolver;

                public class R implements ProviderMethodResolver {
                    public static String resolved() {
                        return "SELECT * FROM resolved_t";
                    }
                }
                """);
        write("p/S.java", """
                package p;

                public class S {
                    public static String provideSql() {
                        return "SELECT * FROM provided_t";
                    }
                }
                """);
        write("p/BaseProvider.java", """
                package p;

                public class BaseProvider {
                    public static String inParent() {
                        return "SELECT * FROM parent_t";
                    }
                }
                """);
        write("p/T.java", """
                package p;

                public class T extends BaseProvider {
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("named", "SELECT * FROM t WHERE id = ?");
        expected.put("namedArray", "SELECT * FROM t");
        expected.put("qualified", "SELECT 1 FROM t");
        expected.put("repeated[mysql]", "SELECT * FROM t LIMIT 1");
        expected.put("repeated[db2]", "SELECT * FROM t FETCH FIRST 1 ROWS ONLY");
        expected.put("listed[mysql]", "SELECT * FROM t LIMIT 2");
        expected.put("listed", "SELECT * FROM t");
        expected.put("escapes", "SELECT * FROM t WHERE name = 'a\"b' AND id = ?");
        expected.put("textBlockEscapes", "SELECT * FROM t WHERE id = ?");
        expected.put("staticImport", "SELECT * FROM t WHERE id = ?");
        expected.put("nested", "SELECT * FROM users");
        expected.put("inherited", "SELECT id, name FROM t");
        expected.put("number", "SELECT * FROM t LIMIT 10");
        expected.put("otherMembers", "SELECT * FROM t");
        expected.put("resolved", "SELECT * FROM resolved_t");
        expected.put("plain", "SELECT * FROM provided_t");
        expected.put("fromParent", "SELECT * FROM parent_t");
        Map<String, String> ours = new LinkedHashMap<>();
        for (SqlStatement s : r.statements()) {
            if (s.namespace().equals("p.M")) {
                ours.put(s.id() + (s.databaseId().isEmpty() ? "" : "[" + s.databaseId() + "]"),
                        normalize(s.plainSql().replaceAll("#\\{[^}]*}", "?")));
            }
        }
        List<String> diffs = new ArrayList<>();
        expected.forEach((k, v) -> {
            if (!normalize(v).equals(ours.get(k))) {
                diffs.add(k + "\n  期待: " + v + "\n  ここ: " + ours.get(k));
            }
        });
        report("annotation-variants", "違い:\n" + String.join("\n", diffs) + "\n読んだ文: " + ours.keySet()
                + "\n警告:\n" + String.join("\n", r.warnings()));
        assertTrue(diffs.isEmpty(), String.join("\n", diffs));
        assertEquals(expected.keySet(), ours.keySet());
    }

    private Configuration parse(Path xml, String databaseId) throws Exception {
        Configuration c = new Configuration();
        c.setDatabaseId(databaseId);
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, c, xml.toString(), c.getSqlFragments()).parse();
        }
        return c;
    }

    private Path write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return p;
    }

    private static void report(String name, String text) throws Exception {
        Path out = Path.of("target", "variants-" + name + ".txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, text, StandardCharsets.UTF_8);
    }

    /** 空白をそろえ、記号の前後の空白を除く（MyBatisCombinationTest と同じ） */
    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").trim().replaceAll(" ?([^\\w\\s]) ?", "$1");
    }
}
