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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 同じ単純名の型が複数あるとき、ソースに書いた名前を Java の規則の順（名指しの import、同じパッケージ、
 * * の import）で結び付けることを確かめる
 */
class ImportPrecedenceTest {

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

    private void mapper(String pkg, String name) throws Exception {
        write(pkg + "/" + name + ".java", "package " + pkg + "; public interface " + name + " { int find(); }");
        write(pkg + "/" + name + ".xml", HEAD + "<mapper namespace=\"" + pkg + "." + name + "\">"
                + "<select id=\"find\">SELECT * FROM " + pkg + "_t</select></mapper>");
    }

    private static List<String> callers(LoadResult r, String fullId) {
        SqlStatement s = r.statements().stream().filter(x -> x.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
        return s.callers().stream().map(c -> c.relativePath().replace('\\', '/') + " " + c.method()).toList();
    }

    @Test
    void singleImportHidesOnDemandImport() throws Exception {
        mapper("a", "UserMapper");
        mapper("b", "UserMapper");
        write("c/Svc.java", "package c; import a.*; import b.UserMapper;"
                + "class Svc { UserMapper m; int run() { return m.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of(), callers(r, "a.UserMapper.find"));
        assertEquals(List.of("c/Svc.java Svc.run"), callers(r, "b.UserMapper.find"));
    }

    @Test
    void samePackageHidesOnDemandImport() throws Exception {
        mapper("x", "OrderMapper");
        mapper("s", "OrderMapper");
        write("s/Svc.java", "package s; import x.*;"
                + "class Svc { OrderMapper m; int run() { return m.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of(), callers(r, "x.OrderMapper.find"));
        assertEquals(List.of("s/Svc.java Svc.run"), callers(r, "s.OrderMapper.find"));
    }

    @Test
    void inheritedFieldUsesTheSuperclassInTheSamePackage() throws Exception {
        mapper("m", "PMapper");
        mapper("m", "QMapper");
        write("s/BaseDao.java", "package s; import m.PMapper; public class BaseDao { protected PMapper pm; }");
        write("x/BaseDao.java", "package x; import m.QMapper; public class BaseDao { protected QMapper pm; }");
        write("s/UserDao.java", "package s; import x.*;"
                + "class UserDao extends BaseDao { int run() { return pm.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of("s/UserDao.java UserDao.run"), callers(r, "m.PMapper.find"));
        assertEquals(List.of(), callers(r, "m.QMapper.find"));
    }

    @Test
    void singleStaticImportHidesOnDemandStaticImport() throws Exception {
        mapper("m", "AMapper");
        mapper("m", "BMapper");
        write("k/Consts.java", "package k; public class Consts { public static final String NS = \"m.AMapper\"; }");
        write("k/Other.java", "package k; public class Other { public static final String NS = \"m.BMapper\"; }");
        write("d/Dao.java", "package d; import static k.Consts.*; import static k.Other.NS;"
                + "import org.apache.ibatis.session.SqlSession;"
                + "class Dao { SqlSession s; Object run() { return s.selectOne(NS + \".find\"); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of(), callers(r, "m.AMapper.find"));
        assertEquals(List.of("d/Dao.java Dao.run"), callers(r, "m.BMapper.find"));
    }

    @Test
    void samePackageClassHidesOnDemandMapper() throws Exception {
        // 同じパッケージの mapper ではない UserMapper（MapStruct など）が、* の import の mapper を隠す
        mapper("m", "UserMapper");
        write("s/UserMapper.java", "package s; public class UserMapper { public int find() { return 0; } }");
        write("s/Svc.java", "package s; import m.*;"
                + "class Svc { UserMapper u; int run() { return u.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of(), callers(r, "m.UserMapper.find"));
    }

    @Test
    void nestedMapperThroughImports() throws Exception {
        write("a/Outer.java", "package a; public class Outer { public interface InnerMapper { int find(); } }");
        write("a/Outer.xml", HEAD + "<mapper namespace=\"a.Outer$InnerMapper\">"
                + "<select id=\"find\">SELECT * FROM a_t</select></mapper>");
        mapper("b", "InnerMapper");
        write("c/S1.java", "package c; import a.Outer.InnerMapper; import b.*;"
                + "class S1 { InnerMapper m; int run() { return m.find(); } }");
        write("c/S2.java", "package c; import a.Outer.*;"
                + "class S2 { InnerMapper m; int run() { return m.find(); } }");
        write("c/S3.java", "package c; import a.Outer.*; import b.InnerMapper;"
                + "class S3 { InnerMapper m; int run() { return m.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of("c/S1.java S1.run", "c/S2.java S2.run"), callers(r, "a.Outer$InnerMapper.find"));
        assertEquals(List.of("c/S3.java S3.run"), callers(r, "b.InnerMapper.find"));
        CallGraph g = CallGraph.build(new JavaSources(dir, r.sourceFiles(), w -> { }), r.sourceFiles(), n -> { });
        assertEquals(List.of("S1.run", "S2.run"), from(g, "a.Outer$InnerMapper", "find"));
        assertEquals(List.of("S3.run"), from(g, "b.InnerMapper", "find"));
    }

    @Test
    void defaultPackage() throws Exception {
        write("UserMapper.java", "public interface UserMapper { int find(); }");
        write("UserMapper.xml", HEAD + "<mapper namespace=\"UserMapper\">"
                + "<select id=\"find\">SELECT * FROM d_t</select></mapper>");
        mapper("b", "UserMapper");
        write("Svc.java", "class Svc { UserMapper m; int run() { return m.find(); } }");
        write("Svc2.java", "import b.UserMapper; class Svc2 { UserMapper m; int run() { return m.find(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of("Svc.java Svc.run"), callers(r, "UserMapper.find"));
        assertEquals(List.of("Svc2.java Svc2.run"), callers(r, "b.UserMapper.find"));
    }

    @Test
    void callGraphUsesTheImportedClassOfTheSameName() throws Exception {
        mapper("m", "AMapper");
        mapper("m", "BMapper");
        write("a/Helper.java", "package a; import m.AMapper;"
                + "public class Helper { AMapper x; public int run() { return x.find(); } }");
        write("b/Helper.java", "package b; import m.BMapper;"
                + "public class Helper { BMapper x; public int run() { return x.find(); } }");
        write("c/Svc.java", "package c; import a.*; import b.Helper;"
                + "class Svc { Helper h; int go() { return h.run(); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        CallGraph g = CallGraph.build(new JavaSources(dir, r.sourceFiles(), w -> { }), r.sourceFiles(), n -> { });
        CallGraph.Method bRun = g.method(g.callsTo("m.BMapper", "find").get(0).from());
        CallGraph.Method aRun = g.method(g.callsTo("m.AMapper", "find").get(0).from());
        assertEquals(List.of("Svc.go"), g.callersOf(bRun.id()).stream().map(c -> g.method(c.from()).displayName()).toList());
        assertEquals(List.of(), g.callersOf(aRun.id()));
    }

    @Test
    void constantClassThroughOnDemandImport() throws Exception {
        // 同じ単純名の定数のクラスが 2 つあれば、* の import で取り込んだほうの値を使う
        mapper("m", "AMapper");
        mapper("m", "BMapper");
        write("a/Ns.java", "package a; public class Ns { public static final String V = \"m.AMapper\"; }");
        write("k/Ns.java", "package k; public class Ns { public static final String V = \"m.BMapper\"; }");
        write("d/Dao.java", "package d; import k.*; import org.apache.ibatis.session.SqlSession;"
                + "class Dao { SqlSession s; Object run() { return s.selectOne(Ns.V + \".find\"); } }");
        LoadResult r = MapperScanner.load(dir, null, true);
        assertEquals(List.of(), callers(r, "m.AMapper.find"));
        assertEquals(List.of("d/Dao.java Dao.run"), callers(r, "m.BMapper.find"));
    }

    private static List<String> from(CallGraph g, String type, String method) {
        return g.callsTo(type, method).stream().map(c -> g.method(c.from()).displayName()).sorted().toList();
    }
}
