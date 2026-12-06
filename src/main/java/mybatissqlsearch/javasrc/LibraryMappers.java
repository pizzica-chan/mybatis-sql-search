package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * SQL を書かなくても、ライブラリが起動時に文を作る mapper と、MyBatis Generator の Example のクラスを探す。
 * これらの文の SQL はソースに無いので、一覧と CRUD 表に出ない。読み込みの警告と、SQL の見つからない呼び出しの検出に使う
 */
public final class LibraryMappers {

    /** 継承するだけで文ができる、ライブラリの mapper の型のパッケージと、表示する名前 */
    private static final Map<String, String> LIBRARIES = new LinkedHashMap<>();
    /** ライブラリの名前から、そのライブラリが作る文の例 */
    private static final Map<String, String> EXAMPLES = new LinkedHashMap<>();

    static {
        add("com.baomidou.mybatisplus.", "MyBatis-Plus", "selectById");
        add("com.mybatisflex.", "MyBatis-Flex", "selectOneById");
        add("tk.mybatis.mapper.", "通用 Mapper（tk.mybatis）", "selectByPrimaryKey");
        add("io.mybatis.mapper.", "MyBatis Mapper（io.mybatis）", "selectByPrimaryKey");
        add("org.mybatis.dynamic.sql.", "MyBatis Dynamic SQL", "count");
    }

    private static void add(String pkg, String name, String example) {
        LIBRARIES.put(pkg, name);
        EXAMPLES.put(name, example);
    }

    /** ライブラリが作る文の例（MyBatis-Plus なら selectById） */
    public static String exampleMethod(String library) {
        return EXAMPLES.getOrDefault(library, "");
    }

    /**
     * @param mapper   ライブラリの型を継承した mapper インターフェース（パッケージ付きの名前）
     * @param base     継承したライブラリの型（パッケージ付きの名前）
     * @param library  ライブラリの名前
     * @param relativePath mapper のファイルのパス
     */
    public record LibraryMapper(String mapper, String base, String library, String relativePath) {
    }

    /**
     * @param exampleClasses MyBatis Generator の Example のクラスのファイル（読み込んだフォルダからのパス）
     */
    public record Result(List<LibraryMapper> mappers, List<String> exampleClasses) {
    }

    private LibraryMappers() {
    }

    public static Result find(JavaSources sources, List<Path> javaFiles) {
        List<LibraryMapper> mappers = new ArrayList<>();
        List<String> examples = new ArrayList<>();
        for (Path file : javaFiles) {
            String text = sources.textOnce(file);
            boolean library = text.contains("interface")
                    && LIBRARIES.keySet().stream().anyMatch(p -> text.contains(p.substring(0, p.length() - 1)));
            // MyBatis Generator は Example のクラスの中に GeneratedCriteria を作る
            boolean example = text.contains("class GeneratedCriteria");
            if (example) {
                examples.add(sources.relative(file));
            }
            if (!library) {
                continue;
            }
            Optional<CompilationUnit> unit;
            try {
                unit = sources.parseOnce(file);
            } catch (RuntimeException | StackOverflowError e) {
                continue;
            }
            if (unit.isEmpty()) {
                continue;
            }
            String pkg = unit.get().getPackageDeclaration().map(d -> d.getNameAsString()).orElse("");
            for (ClassOrInterfaceDeclaration type : unit.get().findAll(ClassOrInterfaceDeclaration.class,
                    ClassOrInterfaceDeclaration::isInterface)) {
                String name = type.getFullyQualifiedName().orElse(pkg.isEmpty()
                        ? type.getNameAsString() : pkg + "." + type.getNameAsString());
                for (ClassOrInterfaceType ext : type.getExtendedTypes()) {
                    String base = resolve(unit.get(), ext.getNameWithScope());
                    String lib = libraryOf(base);
                    if (lib != null) {
                        mappers.add(new LibraryMapper(name, base, lib, sources.relative(file)));
                        break;
                    }
                }
            }
        }
        return new Result(List.copyOf(mappers), List.copyOf(examples));
    }

    private static String libraryOf(String type) {
        for (Map.Entry<String, String> e : LIBRARIES.entrySet()) {
            if (type.startsWith(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    /** 型の名前を、import からパッケージ付きの名前にする。* の import は、ライブラリのパッケージのものだけを使う */
    private static String resolve(CompilationUnit unit, String name) {
        if (name.contains(".")) {
            return name;
        }
        for (ImportDeclaration imp : unit.getImports()) {
            if (!imp.isStatic() && !imp.isAsterisk() && imp.getNameAsString().endsWith("." + name)) {
                return imp.getNameAsString();
            }
        }
        for (ImportDeclaration imp : unit.getImports()) {
            if (!imp.isStatic() && imp.isAsterisk() && libraryOf(imp.getNameAsString() + ".") != null) {
                return imp.getNameAsString() + "." + name;
            }
        }
        return name;
    }
}
