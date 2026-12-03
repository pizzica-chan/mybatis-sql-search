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
import mybatissqlsearch.xml.XNode;
import mybatissqlsearch.xml.XmlLoader;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 動的 SQL の要素を組み合わせた文と、便利な要素を使わずに書いた文を、このツールと実際の MyBatis（3.5.14）の
 * 両方で組み立てて比べる。MyBatis にはすべての条件が真になる引数を渡し、このツールの側は choose で最初の分岐を
 * 選んだ SQL と比べる（MyBatis も、条件がすべて真なら最初の when を選ぶ）。
 */
class MyBatisCombinationTest {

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
        params.put("users", List.of(Map.of("id", 1, "name", "a")));
        params.put("groups", List.of(List.of(1)));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("col", 1);
        params.put("map", map);
    }

    private static final String COMBINATIONS = """
            <mapper namespace="m.C">
              <sql id="cols">${alias}.id, ${alias}.name</sql>
              <sql id="cond"><if test="${f} != null">AND ${col} = #{${f}}</if></sql>
              <sql id="kwTrim"><trim prefix="${kw}" prefixOverrides="AND |OR ">AND id = #{id}</trim></sql>
              <sql id="inList"><foreach collection="ids" item="x" open="${o}" separator="${sep}" close="${c}">#{x}</foreach></sql>
              <sql id="inner">${outer}.id = #{id}</sql>
              <sql id="outer"><include refid="inner"><property name="outer" value="${alias}"/></include></sql>
              <sql id="inherit"><include refid="inner2"/></sql>
              <sql id="inner2">${alias}.name = #{name}</sql>
              <sql id="target1">status = #{status}</sql>
              <sql id="dyn"><include refid="${which}"/></sql>
              <sql id="andStart">AND status = #{status}</sql>
              <sql id="empty"></sql>
              <sql id="whereFrag"><where><if test="name != null">AND name = #{name}</if></where></sql>
              <sql id="cdataFrag"><![CDATA[ ${alias}.id < 10 ]]></sql>

              <select id="w1">SELECT * FROM t <where><if test="name != null">and name = #{name}</if></where></select>
              <select id="w2">SELECT * FROM t <where>
                <if test="name != null">AND	name = #{name}</if></where></select>
              <select id="w3">SELECT * FROM t <where><if test="name != null">
                AND
                name = #{name}</if></where></select>
              <select id="w5">SELECT * FROM t <where><include refid="andStart"/></where></select>
              <select id="w6">SELECT * FROM t <where><choose><when test="name != null">AND name = #{name}</when><otherwise>AND 1=1</otherwise></choose></where></select>
              <select id="w7">SELECT * FROM t WHERE 1=1 <if test="name != null">AND name = #{name}</if></select>
              <select id="w8">SELECT * FROM t <where><if test="name != null">OR name = #{name}</if><if test="status != null">AND status = #{status}</if></where></select>
              <select id="t1">SELECT * FROM t <trim prefix="WHERE" prefixOverrides="AND|OR"><if test="name != null">OR name = #{name}</if></trim></select>
              <select id="t2">SELECT * FROM t <trim prefix="WHERE" prefixOverrides="and |or "><if test="name != null">AND name = #{name}</if></trim></select>
              <select id="t3">SELECT * FROM t WHERE <trim suffixOverrides="AND |OR "><if test="name != null">name = #{name} AND</if></trim></select>
              <insert id="t4">INSERT INTO t <trim prefix="(" suffix=")" suffixOverrides=","><if test="id != null">id,</if><if test="name != null">name,</if></trim> <trim prefix="VALUES (" suffix=")" suffixOverrides=","><if test="id != null">#{id},</if><if test="name != null">#{name},</if></trim></insert>
              <select id="t5">SELECT * FROM t <trim prefix="WHERE" prefixOverrides="AND "><trim prefixOverrides="OR ">OR AND name = #{name}</trim></trim></select>
              <select id="t6">SELECT * FROM t <trim prefix="WHERE"><if test="name != null">name = #{name}</if></trim></select>
              <select id="t7">SELECT * FROM t <trim suffix="ORDER BY id"><if test="name != null">WHERE name = #{name}</if></trim></select>
              <select id="t8">SELECT * FROM t <trim prefix="WHERE" prefixOverrides="AND |OR " suffixOverrides=" AND| OR"><if test="name != null">AND name = #{name} OR</if></trim></select>
              <update id="s1">UPDATE t <set><if test="name != null">, name = #{name}</if><if test="status != null">, status = #{status}</if></set> WHERE id = #{id}</update>
              <update id="s2">UPDATE t <trim prefix="SET" suffixOverrides=","><if test="name != null">name = #{name},</if></trim> WHERE id = #{id}</update>
              <update id="s3">UPDATE t <set><choose><when test="name != null">name = #{name},</when><otherwise>name = NULL,</otherwise></choose></set> WHERE id = #{id}</update>
              <update id="s4">UPDATE t <set><foreach collection="map" index="k" item="v" separator=",">${k} = #{v}</foreach></set> WHERE id = #{id}</update>
              <update id="s5">UPDATE t SET <trim suffixOverrides=","><if test="name != null">name = #{name},</if><if test="status != null">status = #{status},</if></trim> WHERE id = #{id}</update>
              <select id="i1">SELECT <include refid="cols"><property name="alias" value="u"/></include> FROM t u WHERE 1=1 <include refid="cond"><property name="f" value="name"/><property name="col" value="u.name"/></include></select>
              <select id="i2">SELECT * FROM t <include refid="kwTrim"><property name="kw" value="WHERE"/></include></select>
              <select id="i3">SELECT * FROM t WHERE id IN <include refid="inList"><property name="o" value="("/><property name="sep" value=","/><property name="c" value=")"/></include></select>
              <select id="i4">SELECT * FROM t u WHERE <include refid="outer"><property name="alias" value="u"/></include></select>
              <select id="i5">SELECT * FROM t u WHERE <include refid="inherit"><property name="alias" value="u"/></include></select>
              <select id="i6">SELECT * FROM t WHERE <include refid="dyn"><property name="which" value="target1"/></include></select>
              <select id="i7">SELECT * FROM t <include refid="whereFrag"/></select>
              <select id="i8">SELECT * FROM t <include refid="empty"/> WHERE id = #{id}</select>
              <select id="i9">SELECT * FROM t WHERE 1=1 <if test="name != null"><include refid="andStart"/></if></select>
              <select id="i10">SELECT * FROM t u WHERE <include refid="cdataFrag"><property name="alias" value="u"/></include></select>
              <select id="f1">SELECT * FROM t WHERE <foreach collection="users" item="u" separator=" OR " open="(" close=")"><trim prefixOverrides="AND ">AND id = #{u.id} <if test="u.name != null">AND name = #{u.name}</if></trim></foreach></select>
              <select id="f2">SELECT * FROM t WHERE <foreach collection="groups" item="g" separator=" OR "><foreach collection="g" item="x" open="id IN (" separator="," close=")">#{x}</foreach></foreach></select>
              <insert id="f3">INSERT INTO t (id, name) VALUES <foreach collection="users" item="u" separator=",">(#{u.id}, #{u.name})</foreach></insert>
              <select id="f4">SELECT * FROM t WHERE id IN (<trim suffixOverrides=","><foreach collection="ids" item="x">#{x},</foreach></trim>)</select>
              <select id="f5"><foreach collection="ids" item="x" separator=" UNION ALL ">SELECT * FROM t WHERE id = #{x}</foreach></select>
              <select id="f6">SELECT * FROM t WHERE id IN <foreach collection="ids" item="x" index="i" open="(" separator="," close=")">#{x}</foreach> ORDER BY id</select>
              <select id="f7">SELECT * FROM t <where><foreach collection="ids" item="x" open="AND id IN (" separator="," close=")">#{x}</foreach></where></select>
              <select id="c1">SELECT * FROM t <choose><when test="name != null"><choose><when test="status != null">WHERE name = #{name} AND status = #{status}</when><otherwise>WHERE name = #{name}</otherwise></choose></when><otherwise>WHERE 1=1</otherwise></choose></select>
              <select id="c2">SELECT * FROM t WHERE <foreach collection="users" item="u" separator=" OR "><choose><when test="u.name != null">name = #{u.name}</when><otherwise>id = #{u.id}</otherwise></choose></foreach></select>
              <select id="c3">SELECT * FROM t <choose><when test="name != null">WHERE name = #{name}</when></choose></select>
              <select id="c4">SELECT * FROM t <choose>  <!-- c --> <when test="name != null">WHERE name = #{name}</when> <otherwise>WHERE 1=1</otherwise></choose></select>
              <select id="x1">SELECT id<!-- , name -->FROM t</select>
              <select id="x2">SELECT * FROM t WHERE id <![CDATA[<]]>#{id}</select>
              <select id="x3">SELECT * FROM t WHERE id = 1<if test="name != null">AND name = #{name}</if></select>
              <select id="x4">SELECT * FROM t WHERE a = 1 -- note
                <if test="name != null">AND name = #{name}</if></select>
              <select id="x5">SELECT * FROM t WHERE name = 'a&amp;b' AND id &lt;&gt; #{id}</select>
              <select id="x6"><![CDATA[SELECT * FROM t WHERE id < #{id} <if test="x">AND 1</if>]]></select>
              <select id="x7">SELECT * FROM t WHERE id = #{id,jdbcType=INTEGER} AND name = #{ name , javaType=string }</select>
              <select id="b1"><bind name="p" value="'%' + name + '%'"/><bind name="list" value="ids"/>SELECT * FROM t WHERE name LIKE #{p} AND id IN <foreach collection="list" item="x" open="(" separator="," close=")">#{x}</foreach></select>
              <select id="b2">SELECT * FROM t WHERE <foreach collection="users" item="u" separator=" OR "><bind name="pat" value="'%' + u.name + '%'"/>name LIKE #{pat}</foreach></select>
              <insert id="k1"><selectKey keyProperty="id" order="BEFORE" resultType="int">SELECT nextval('seq')</selectKey>INSERT INTO t (id) VALUES (#{id})</insert>
            </mapper>
            """;

    @Test
    void combinationsMatchMyBatis() throws Exception {
        Path xml = write("m/C.xml", HEAD + COMBINATIONS);
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, xml.toString(), configuration.getSqlFragments()).parse();
        }
        XNode root = XmlLoader.parse(Files.readAllBytes(xml), xml.toString());
        Map<String, List<SqlResolver.Fragment>> fragments = new HashMap<>();
        for (XNode sql : root.childElements("sql")) {
            fragments.computeIfAbsent("m.C." + sql.attr("id"), k -> new ArrayList<>())
                    .add(new SqlResolver.Fragment("m.C", sql, "", "C.xml:" + sql.startLine()));
        }
        List<String> warnings = new ArrayList<>();
        SqlResolver resolver = new SqlResolver(fragments, Map.of(), warnings::add);
        List<String> diffs = new ArrayList<>();
        int compared = 0;
        for (XNode s : root.children()) {
            if (s.isText() || s.name().equals("sql")) {
                continue;
            }
            String id = s.attr("id");
            if (id.equals("s4")) {
                // foreach の item と index を ${...} に書いた値は、実行時にしか分からない
                continue;
            }
            String expected = normalize(configuration.getMappedStatement("m.C." + id).getBoundSql(params).getSql());
            String ours = normalize(resolver.resolve("m.C", s, "C.xml:" + s.startLine(), "").variants().get(0)
                    .replaceAll("#\\{[^}]*}", "?"));
            compared++;
            if (!expected.equals(ours)) {
                diffs.add(id + "\n  MyBatis: " + expected + "\n  ここ   : " + ours);
            }
        }
        LoadResult r = MapperScanner.load(dir, null);
        List<String> unparsed = r.statements().stream().filter(st -> !st.analysis().parsed())
                .map(st -> st.id() + ": " + st.analysis().error()).toList();
        report("combinations", "比べた文: " + compared + "\n違い:\n" + String.join("\n", diffs)
                + "\n構文解析できない文:\n" + String.join("\n", unparsed) + "\n警告:\n" + String.join("\n", r.warnings()));
        assertTrue(diffs.isEmpty(), String.join("\n", diffs));
    }

    /** 結果を target の下に書く（コンソールは文字コードが環境で変わるため）。 */
    private static void report(String name, String text) throws Exception {
        Path out = Path.of("target", "combination-" + name + ".txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, text, StandardCharsets.UTF_8);
    }

    @Test
    void xmlEdgeCases() throws Exception {
        write("mybatis-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE configuration PUBLIC "-//mybatis.org//DTD Config 3.0//EN"
                  "https://mybatis.org/dtd/mybatis-3-config.dtd">
                <configuration>
                  <properties><property name="tbl" value="users"/><property name="kwc" value="WHERE"/></properties>
                </configuration>
                """);
        Path xml = write("m/E.xml", HEAD.replace("mybatis-3-mapper.dtd\">", "mybatis-3-mapper.dtd\" [\n"
                + "  <!ENTITY cols \"id, name\">\n]>") + """
                <mapper namespace="m.E">
                  <sql id="frag">AND status = #{status}</sql>
                  <select id="e1">SELECT &cols; FROM t</select>
                  <select id="e2">SELECT * FROM ${tbl} <trim prefix="${kwc}" prefixOverrides="AND ">AND id = #{id}</trim></select>
                  <select id="e3">SELECT * FROM t <where><if test="name != null">a = 1</if><if test="status != null">AND b = 2</if></where></select>
                  <select id="e4">SELECT * FROM t <where>a = 1<include refid="frag"/></where></select>
                  <select id="e5">SELECT * FROM t <where>
                      <if test="name != null">a = 1</if>
                      <if test="status != null">AND b = 2</if>
                    </where></select>
                  <select id="e6">SELECT id,<![CDATA[name]]>FROM t</select>
                  <select id="e7">SELECT * FROM t <where><if test="name != null">AND(name = #{name} OR status = #{status})</if></where></select>
                </mapper>
                """);
        java.util.Properties vars = new java.util.Properties();
        vars.setProperty("tbl", "users");
        vars.setProperty("kwc", "WHERE");
        configuration.setVariables(vars);
        try (InputStream in = Files.newInputStream(xml)) {
            new XMLMapperBuilder(in, configuration, xml.toString(), configuration.getSqlFragments()).parse();
        }
        LoadResult r = MapperScanner.load(dir, null);
        List<String> diffs = new ArrayList<>();
        for (String id : List.of("e1", "e2", "e3", "e4", "e5", "e6", "e7")) {
            String expected = normalize(configuration.getMappedStatement("m.E." + id).getBoundSql(params).getSql());
            String ours = ourPlain(r, "m.E." + id);
            if (!expected.equals(ours)) {
                diffs.add(id + "\n  MyBatis: " + expected + "\n  ここ   : " + ours);
            }
        }
        assertEquals(2, r.warnings().stream().filter(w -> w.contains("語がつながり")).count(), r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("「WHERE AND(name")),
                r.warnings().toString());
        report("xml", "違い:\n" + String.join("\n", diffs) + "\n警告:\n" + String.join("\n", r.warnings()));
        assertTrue(diffs.isEmpty(), String.join("\n", diffs));
    }

    @Test
    void annotationsAndProvidersMatchMyBatis() throws Exception {
        write("p/A.java", """
                package p;

                import java.util.List;
                import java.util.Map;
                import org.apache.ibatis.annotations.*;

                public interface A {
                    String TBL = "t";

                    @Select({"<script>", "SELECT * FROM t",
                            "<where><if test='name != null'>AND name = #{name}</if>",
                            "<if test='status != null'>AND status = #{status}</if></where>", "</script>"})
                    List<Object> a1(Map<String, Object> p);

                    @Select({"SELECT * FROM " + TBL, "WHERE id = #{id}"})
                    Object a2(int id);

                    @Select(" <script>SELECT * FROM t <if test='name != null'>WHERE name = #{name}</if></script>")
                    Object a3(String name);

                    @Select(\"\"\"
                        <script>
                        SELECT * FROM t WHERE id IN
                        <foreach collection='ids' item='x' open='(' separator=',' close=')'>#{x}</foreach>
                        </script>
                        \"\"\")
                    Object a4(List<Integer> ids);

                    @Select("<script>SELECT * FROM t WHERE id <![CDATA[ < ]]> #{id} <if test='name != null'>AND name = #{name}</if></script>")
                    Object a5(Map<String, Object> p);

                    @Select("<script><bind name='p' value=\\\"'%' + name + '%'\\\"/>SELECT * FROM t WHERE name LIKE #{p}</script>")
                    Object a6(String name);

                    @Update("<script>UPDATE t <set><if test='name != null'>name = #{name},</if><if test='status != null'>status = #{status},</if></set> WHERE id = #{id}</script>")
                    int a7(Map<String, Object> p);

                    @Select("<script>SELECT * FROM t <where><choose><when test='name != null'>AND name = #{name}</when><otherwise>AND id = 0</otherwise></choose></where></script>")
                    Object a8(Map<String, Object> p);

                    @SelectProvider(type = P.class, method = "b1")
                    Object b1();

                    @SelectProvider(type = P.class, method = "b2")
                    Object b2();

                    @InsertProvider(type = P.class, method = "b3")
                    int b3();

                    @SelectProvider(type = P.class, method = "b4")
                    Object b4(Map<String, Object> p);

                    @UpdateProvider(type = P.class, method = "b5")
                    int b5();

                    @SelectProvider(type = P.class, method = "b6")
                    Object b6(Map<String, Object> p);

                    @DeleteProvider(type = P.class, method = "b7")
                    int b7();

                    @SelectProvider(type = P.class, method = "b8")
                    Object b8();

                    @SelectProvider(type = P.class, method = "b9")
                    Object b9(Map<String, Object> p);

                    @DeleteProvider(value = P.class, method = "b7")
                    int b10();

                    @SelectProvider(type = P.class, method = "b11")
                    Object b11();

                    @SelectProvider(type = P.class, method = "b12")
                    Object b12();

                    @SelectProvider(type = P.class, method = "b13")
                    Object b13(Map<String, Object> p);
                }
                """);
        write("p/P.java", """
                package p;

                import java.util.Map;
                import java.util.StringJoiner;
                import org.apache.ibatis.jdbc.SQL;

                public class P {
                    private static final String COLS = "id, name";

                    public static String b1() {
                        return new SQL() {{
                            SELECT("id", "name");
                            FROM("t");
                            LEFT_OUTER_JOIN("u ON u.id = t.uid");
                            WHERE("id = #{id}");
                            OR();
                            WHERE("name = #{name}");
                            AND();
                            WHERE("status = 1");
                            GROUP_BY("name");
                            HAVING("COUNT(*) > 1");
                            ORDER_BY("id DESC", "name");
                            LIMIT(10);
                            OFFSET(5);
                        }}.toString();
                    }

                    public static String b2() {
                        return new SQL().SELECT("*").FROM("t")
                                .WHERE("id IN (" + new SQL().SELECT("tid").FROM("u").WHERE("u.x = 1").toString() + ")")
                                .toString();
                    }

                    public static String b3() {
                        return new SQL().INSERT_INTO("t").INTO_COLUMNS("id", "name").INTO_VALUES("#{a}", "#{b}")
                                .ADD_ROW().INTO_VALUES("#{c}", "#{d}").toString();
                    }

                    public static String b4(Map<String, Object> p) {
                        SQL sql = new SQL().SELECT(COLS).FROM("t");
                        if (p.get("name") != null) {
                            sql.WHERE("name = #{name}");
                        }
                        if (p.get("status") != null) {
                            sql.WHERE("status = #{status}");
                        }
                        return sql.toString();
                    }

                    public static String b5() {
                        return new SQL() {{
                            UPDATE("t");
                            SET("a = 1", "b = 2");
                            WHERE("id = 1");
                        }}.toString();
                    }

                    public static String b6(Map<String, Object> p) {
                        StringBuilder sb = new StringBuilder("SELECT * FROM t");
                        sb.append(" WHERE 1=1");
                        if (p.get("name") != null) {
                            sb.append(" AND name = #{name}");
                        }
                        return sb.toString();
                    }

                    public static String b8() {
                        String sub = new SQL() {{
                            SELECT("tid");
                            FROM("u");
                        }}.toString();
                        return new SQL().SELECT("*").FROM("t").WHERE("id IN (" + sub + ")").toString();
                    }

                    public static String b9() {
                        return "<script>SELECT * FROM t <where><if test='name != null'>AND name = #{name}</if></where></script>";
                    }

                    public static String b11() {
                        return build("t2");
                    }

                    private static String build(String table) {
                        return new SQL().SELECT("*").FROM(table).toString();
                    }

                    public static String b12() {
                        StringJoiner j = new StringJoiner(" AND ", " WHERE ", "");
                        j.add("a = 1");
                        j.add("b = 2");
                        return "SELECT * FROM t" + j;
                    }

                    public static String b13(Map<String, Object> p) {
                        SQL sql = new SQL();
                        sql.SELECT("*").FROM("t");
                        addConditions(sql, p);
                        sql.ORDER_BY("id");
                        return sql.toString();
                    }

                    private static void addConditions(SQL sql, Map<String, Object> p) {
                        sql.WHERE("deleted = 0");
                        if (p.get("name") != null) {
                            sql.WHERE("name = #{name}");
                        }
                    }

                    public static String b7() {
                        return new SQL().DELETE_FROM("t").WHERE("id = #{id}").toString();
                    }
                }
                """);
        Map<String, String> expected = new LinkedHashMap<>();
        java.util.function.Function<List<String>, String> script = parts -> {
            String joined = String.join(" ", parts).trim();
            return normalize(new XMLLanguageDriver().createSqlSource(configuration, joined, Map.class)
                    .getBoundSql(params).getSql());
        };
        expected.put("a1", script.apply(List.of("<script>", "SELECT * FROM t",
                "<where><if test='name != null'>AND name = #{name}</if>",
                "<if test='status != null'>AND status = #{status}</if></where>", "</script>")));
        expected.put("a2", script.apply(List.of("SELECT * FROM t", "WHERE id = #{id}")));
        expected.put("a3", script.apply(List.of(" <script>SELECT * FROM t <if test='name != null'>WHERE name = #{name}</if></script>")));
        expected.put("a4", script.apply(List.of("<script>\nSELECT * FROM t WHERE id IN\n"
                + "<foreach collection='ids' item='x' open='(' separator=',' close=')'>#{x}</foreach>\n</script>\n")));
        expected.put("a5", script.apply(List.of("<script>SELECT * FROM t WHERE id <![CDATA[ < ]]> #{id} <if test='name != null'>AND name = #{name}</if></script>")));
        expected.put("a6", script.apply(List.of("<script><bind name='p' value=\"'%' + name + '%'\"/>SELECT * FROM t WHERE name LIKE #{p}</script>")));
        expected.put("a7", script.apply(List.of("<script>UPDATE t <set><if test='name != null'>name = #{name},</if><if test='status != null'>status = #{status},</if></set> WHERE id = #{id}</script>")));
        // a8 は choose のすべての分岐を残すので、MyBatis の 1 つの結果とは比べない
        expected.put("b1", sqlOf(new org.apache.ibatis.jdbc.SQL() {{
            SELECT("id", "name");
            FROM("t");
            LEFT_OUTER_JOIN("u ON u.id = t.uid");
            WHERE("id = #{id}");
            OR();
            WHERE("name = #{name}");
            AND();
            WHERE("status = 1");
            GROUP_BY("name");
            HAVING("COUNT(*) > 1");
            ORDER_BY("id DESC", "name");
            LIMIT(10);
            OFFSET(5);
        }}.toString()));
        expected.put("b2", sqlOf(new org.apache.ibatis.jdbc.SQL().SELECT("*").FROM("t")
                .WHERE("id IN (" + new org.apache.ibatis.jdbc.SQL().SELECT("tid").FROM("u").WHERE("u.x = 1").toString() + ")")
                .toString()));
        expected.put("b3", sqlOf(new org.apache.ibatis.jdbc.SQL().INSERT_INTO("t").INTO_COLUMNS("id", "name")
                .INTO_VALUES("#{a}", "#{b}").ADD_ROW().INTO_VALUES("#{c}", "#{d}").toString()));
        expected.put("b4", sqlOf(new org.apache.ibatis.jdbc.SQL().SELECT("id, name").FROM("t").WHERE("name = #{name}")
                .WHERE("status = #{status}").toString()));
        expected.put("b5", sqlOf(new org.apache.ibatis.jdbc.SQL() {{
            UPDATE("t");
            SET("a = 1", "b = 2");
            WHERE("id = 1");
        }}.toString()));
        expected.put("b6", sqlOf("SELECT * FROM t WHERE 1=1 AND name = #{name}"));
        expected.put("b8", sqlOf("SELECT * FROM t WHERE (id IN (SELECT tid FROM u))"));
        expected.put("b9", script.apply(List.of(
                "<script>SELECT * FROM t <where><if test='name != null'>AND name = #{name}</if></where></script>")));
        expected.put("b10", sqlOf(new org.apache.ibatis.jdbc.SQL().DELETE_FROM("t").WHERE("id = #{id}").toString()));
        expected.put("b11", sqlOf("SELECT * FROM t2"));
        expected.put("b12", sqlOf("SELECT * FROM t WHERE a = 1 AND b = 2"));
        expected.put("b13", sqlOf(new org.apache.ibatis.jdbc.SQL().SELECT("*").FROM("t").WHERE("deleted = 0")
                .WHERE("name = #{name}").ORDER_BY("id").toString()));
        expected.put("b7", sqlOf(new org.apache.ibatis.jdbc.SQL().DELETE_FROM("t").WHERE("id = #{id}").toString()));

        LoadResult r = MapperScanner.load(dir, null);
        List<String> diffs = new ArrayList<>();
        expected.forEach((id, sql) -> {
            String ours = r.statements().stream().anyMatch(x -> x.fullId().equals("p.A." + id))
                    ? ourPlain(r, "p.A." + id) : "(文がありません)";
            if (!sql.equals(ours)) {
                diffs.add(id + "\n  MyBatis: " + sql + "\n  ここ   : " + ours);
            }
        });
        List<String> unparsed = r.statements().stream().filter(st -> !st.analysis().parsed())
                .map(st -> st.id() + ": " + st.analysis().error()).toList();
        report("annotations", "違い:\n" + String.join("\n", diffs) + "\n構文解析できない文:\n"
                + String.join("\n", unparsed) + "\n警告:\n" + String.join("\n", r.warnings()));
        assertTrue(diffs.isEmpty(), String.join("\n", diffs));
    }

    /**
     * choose を使わずに、同時には真にならない if を並べた文。すべての if を残すと ORDER BY が 2 回続くような SQL になるので、
     * 同時に真にならない if は、choose の分岐と同じように 1 つずつ選んで構文解析する。
     */
    @Test
    void exclusiveIfsWithoutChooseAreParsed() throws Exception {
        write("m/X.xml", HEAD + """
                <mapper namespace="m.X">
                  <select id="sort">SELECT * FROM t ORDER BY id
                    <if test="sort == 'asc'">ASC</if><if test="sort == 'desc'">DESC</if></select>
                  <select id="order">SELECT * FROM t
                    <if test="sortCol != null">ORDER BY ${sortCol}</if>
                    <if test="sortCol == null">ORDER BY id</if></select>
                  <select id="tableByType">SELECT * FROM
                    <if test="type == 'a'.toString()">a_items</if>
                    <if test="type == 'b'.toString()">b_items</if>
                    WHERE id = #{id}</select>
                  <select id="flag">SELECT * FROM t
                    <if test="desc">ORDER BY id DESC</if>
                    <if test="!desc">ORDER BY id</if></select>
                  <select id="db">SELECT * FROM t
                    <if test="_databaseId == 'oracle'">WHERE ROWNUM &lt;= 10</if>
                    <if test="_databaseId == 'mysql'">LIMIT 10</if></select>
                  <select id="equals">SELECT * FROM
                    <if test="'a'.equals(kind)">a_items</if>
                    <if test="kind.equals('b')">b_items</if></select>
                  <select id="mixed">SELECT * FROM t WHERE 1=1
                    <if test="name != null and name != ''">AND name = #{name}</if>
                    <if test="status != null">AND status = #{status}</if>
                    <if test="sort == 'asc'">ORDER BY id ASC</if><if test="sort == 'desc'">ORDER BY id DESC</if></select>
                  <select id="twoPlaces">SELECT
                    <if test="type == 'a'">a.name</if><if test="type == 'b'">b.title</if>
                    FROM <if test="type == 'a'">a_items a</if><if test="type == 'b'">b_items b</if></select>
                </mapper>
                """);
        LoadResult r = MapperScanner.load(dir, null);
        List<String> problems = new ArrayList<>();
        for (SqlStatement s : r.statements()) {
            if (!s.analysis().parsed() || s.analysis().failed() > 0) {
                problems.add(s.id() + ": parsed=" + s.analysis().parsed() + " failed=" + s.analysis().failed()
                        + " " + s.analysis().error() + " / " + s.tables());
            }
        }
        report("exclusive", String.join("\n", problems) + "\n" + r.statements().stream()
                .map(s -> s.id() + " " + s.tables()).reduce("", (x, y) -> x + "\n" + y));
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        assertEquals("a_items(R), b_items(R)", get(r, "m.X.tableByType").tables());
        assertEquals("a_items(R), b_items(R)", get(r, "m.X.twoPlaces").tables());
        // 表示と検索に使う SQL は、これまでどおりすべての if を残す
        assertEquals("SELECT * FROM t ORDER BY id ASC DESC", SqlText.collapse(get(r, "m.X.sort").plainSql()));
    }

    private static SqlStatement get(LoadResult r, String fullId) {
        return r.statements().stream().filter(x -> x.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private static String sqlOf(String sql) {
        return normalize(sql.replaceAll("#\\{[^}]*}", "?"));
    }

    private Path write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return p;
    }

    /**
     * 空白をそろえる。記号の前後の空白は、MyBatis とこのツールで違っても SQL の意味が変わらないので除く
     * （語と語の間の空白は残すので、「1AND」と「1 AND」は違うものとして比べる）。
     */
    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").trim().replaceAll(" ?([^\\w\\s]) ?", "$1");
    }

    private static String ourPlain(LoadResult r, String fullId) {
        SqlStatement s = r.statements().stream().filter(x -> x.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
        return normalize(s.plainSql().replaceAll("#\\{[^}]*}", "?"));
    }

    @SuppressWarnings("unused")
    private String myBatisScript(String script) {
        return normalize(new XMLLanguageDriver().createSqlSource(configuration, script, Map.class)
                .getBoundSql(params).getSql());
    }

    @SuppressWarnings("unused")
    private static void same(String a, String b) {
        assertEquals(a, b);
    }
}
