package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 同じ mapper を、このツールと実際の MyBatis（テストの依存に入れた 3.5.14）の両方で組み立てて、SQL を比べる。
 * このツールはすべての if を残すので、MyBatis にはすべての条件が真になる引数を渡す。
 * 比べるときは #{...} と MyBatis の ? をそろえ、空白を 1 つにまとめる。
 */
class RealMyBatisTest {

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
            + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n";

    @TempDir
    Path dir;

    private Configuration configuration;
    private Map<String, Object> params;

    @BeforeEach
    void setUp() {
        configuration = new Configuration();
        params = new HashMap<>();
        params.put("id", 1);
        params.put("name", "a");
        params.put("status", "s");
        params.put("ids", List.of(1));
        params.put("orderCol", "id");
    }

    private Path write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return p;
    }

    private void parseWithMyBatis(Path xml) throws Exception {
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, xml.toString(), configuration.getSqlFragments()).parse();
        }
    }

    private String myBatisSql(String fullId) {
        return normalize(configuration.getMappedStatement(fullId).getBoundSql(params).getSql());
    }

    private static String ourSql(LoadResult r, String fullId) {
        SqlStatement s = r.statements().stream().filter(x -> x.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
        return normalize(s.plainSql().replaceAll("#\\{[^}]*}", "?"));
    }

    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").trim();
    }

    @Test
    void dynamicSqlMatchesMyBatis() throws Exception {
        Path xml = write("m/T.xml", HEAD + """
                <mapper namespace="m.T">
                  <sql id="cols">${alias}.id, ${alias}.name</sql>
                  <sql id="byStatus">AND status = #{status}</sql>
                  <select id="includes">
                    SELECT <include refid="cols"><property name="alias" value="u"/></include> FROM users u
                    <where>
                      <if test="name != null">AND name = #{name}</if>
                      <include refid="byStatus"/>
                    </where>
                  </select>
                  <update id="set">
                    UPDATE users
                    <set>
                      <if test="name != null">name = #{name},</if>
                      <if test="status != null">status = #{status},</if>
                    </set>
                    WHERE id = #{id}
                  </update>
                  <select id="trimAndForeach">
                    SELECT * FROM users
                    <trim prefix="WHERE" prefixOverrides="AND |OR ">
                      OR id IN
                      <foreach collection="ids" item="x" open="(" separator="," close=")">#{x}</foreach>
                    </trim>
                  </select>
                  <select id="cdata">SELECT * FROM users WHERE id <![CDATA[ < ]]> #{id} AND id &gt; 0</select>
                  <select id="bind">
                    <bind name="pattern" value="'%' + name + '%'"/>
                    SELECT * FROM users WHERE name LIKE #{pattern}
                  </select>
                </mapper>
                """);
        parseWithMyBatis(xml);
        LoadResult r = MapperScanner.load(dir, null);
        for (String id : List.of("includes", "set", "trimAndForeach", "cdata", "bind")) {
            assertEquals(myBatisSql("m.T." + id), ourSql(r, "m.T." + id), id);
        }
    }

    @Test
    void bareWhenFailsInMapperXmlButWorksInScript() throws Exception {
        Path xml = write("m/W.xml", HEAD + "<mapper namespace=\"m.W\"><select id=\"w\">SELECT * FROM users "
                + "<when test=\"name != null\">WHERE name = #{name}</when></select></mapper>");
        // mapper XML では DTD の検証で失敗する
        assertThrows(BuilderException.class, () -> parseWithMyBatis(xml));
        // <script> では if と同じに扱う
        String script = "<script>SELECT * FROM users <when test='name != null'>WHERE name = #{name}</when>"
                + "<otherwise>ORDER BY id</otherwise></script>";
        String expected = normalize(new XMLLanguageDriver().createSqlSource(configuration, script, Map.class)
                .getBoundSql(params).getSql());
        write("p/M.java", "package p;\nimport org.apache.ibatis.annotations.*;\npublic interface M {\n"
                + "    @Select(\"" + script.replace("\"", "\\\"") + "\")\n    Object w(Object name);\n}\n");

        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(expected, ourSql(r, "p.M.w"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("m/W.xml".replace('/', java.io.File.separatorChar))
                && w.contains("choose の外の <when>")), r.warnings().toString());
        assertTrue(r.warnings().stream().noneMatch(w -> w.contains("M.java")), r.warnings().toString());
    }

    @Test
    void mapperWithoutDoctypeFailsInMyBatisAndIsWarnedHere() throws Exception {
        Path xml = write("m/N.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<mapper namespace=\"m.N\"><select id=\"s\">SELECT 1</select></mapper>");
        assertThrows(BuilderException.class, () -> parseWithMyBatis(xml));
        LoadResult r = MapperScanner.load(dir, null);
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("DOCTYPE がありません")), r.warnings().toString());
    }

    @Test
    void mapperWithoutNamespaceFailsInMyBatisAndIsWarnedHere() throws Exception {
        Path xml = write("m/NoNs.xml", HEAD + "<mapper><select id=\"s\">SELECT 1</select></mapper>");
        BuilderException e = assertThrows(BuilderException.class, () -> parseWithMyBatis(xml));
        assertTrue(String.valueOf(e.getCause()).contains("namespace cannot be empty"), String.valueOf(e.getCause()));
        LoadResult r = MapperScanner.load(dir, null);
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("namespace がありません")), r.warnings().toString());
    }

    @Test
    void unknownElementFailsInMyBatisAndIsWarnedHere() throws Exception {
        Path xml = write("m/E.xml", HEAD
                + "<mapper namespace=\"m.E\"><select id=\"bold\">SELECT * FROM t WHERE <b>x = 1</b></select></mapper>");
        // mapper XML は DTD で検証するので、読み込みの時点で失敗する
        assertThrows(BuilderException.class, () -> parseWithMyBatis(xml));
        // <script> は DTD で検証しないので、XMLScriptBuilder が知らない要素として失敗する
        BuilderException e = assertThrows(BuilderException.class, () -> new XMLLanguageDriver()
                .createSqlSource(configuration, "<script>SELECT * FROM t WHERE <b>x = 1</b></script>", Object.class));
        assertTrue(e.getMessage().contains("Unknown element <b>"), e.getMessage());

        LoadResult r = MapperScanner.load(dir, null);
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("<b> は MyBatis の SQL の中では使えない")),
                r.warnings().toString());
    }

    @Test
    void configPropertiesInStatementBody() throws Exception {
        write("mybatis-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE configuration PUBLIC "-//mybatis.org//DTD Config 3.0//EN"
                  "https://mybatis.org/dtd/mybatis-3-config.dtd">
                <configuration>
                  <properties><property name="tbl" value="users"/></properties>
                </configuration>
                """);
        Path xml = write("m/P.xml", HEAD + """
                <mapper namespace="m.P">
                  <sql id="from">FROM ${tbl}</sql>
                  <select id="viaInclude">SELECT * <include refid="from"/></select>
                  <select id="direct">SELECT * FROM ${tbl}</select>
                </mapper>
                """);
        Properties vars = new Properties();
        vars.setProperty("tbl", "users");
        configuration.setVariables(vars);
        parseWithMyBatis(xml);
        LoadResult r = MapperScanner.load(dir, null);
        assertEquals(myBatisSql("m.P.viaInclude"), ourSql(r, "m.P.viaInclude"));
        params.put("tbl", "runtime_value");
        assertEquals(myBatisSql("m.P.direct"), ourSql(r, "m.P.direct"));
    }
}
