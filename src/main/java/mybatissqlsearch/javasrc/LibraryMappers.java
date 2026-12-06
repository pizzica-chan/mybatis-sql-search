package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.javasrc.MybatisPlusTables.TableNaming;

/**
 * SQL を書かなくても、ライブラリ（{@link Library}）が起動時に文を作る mapper と、MyBatis Generator の Example のクラスを探す。
 * これらの文の SQL はソースに無いので、一覧と CRUD 表に出ない。読み込みの警告と、SQL の見つからない呼び出しの検出に使う
 */
public final class LibraryMappers {

    /**
     * @param mapper   ライブラリの型を継承した mapper インターフェース（パッケージ付きの名前）
     * @param base     継承したライブラリの型（パッケージ付きの名前）
     * @param library  ライブラリ
     * @param relativePath mapper のファイルのパス
     * @param table   ライブラリが作る文が使うテーブルを、エンティティから推定した名前（小文字）。推定できなければ null
     * @param declaredMethods mapper に書いたメソッドの名前。ライブラリが作る文のメソッドではない
     */
    public record LibraryMapper(String mapper, String base, Library library, String relativePath, String table,
                                Set<String> declaredMethods) {
    }

    /**
     * @param services       ライブラリのサービスの型（MyBatis-Plus の IService、ServiceImpl）を継承したクラスとインターフェース。
     *                       mapper には LibraryMapper の mapper と同じく、クラスの名前を入れる
     * @param exampleClasses MyBatis Generator の Example のクラスのファイル（読み込んだフォルダからのパス）
     * @param wrapperTables  Wrapper の inSql や apply などに書いた SQL の、from と join の後ろのテーブル（小文字）。
     *                       MyBatis-Plus の文はエンティティのテーブルのほかに、これらのテーブルも使うことがある。
     *                       変数に入れた SQL や、テーブル名を足して組み立てた SQL があって、テーブルが分からなければ null
     * @param unknownReason  MyBatis-Plus の文のテーブルを推定できない理由（見つけた場所を付ける）。推定できるときは null
     */
    public record Result(List<LibraryMapper> mappers, List<LibraryMapper> services, List<String> exampleClasses,
                         List<String> wrapperTables, String unknownReason) {
    }

    private LibraryMappers() {
    }

    public static Result find(JavaSources sources, List<Path> javaFiles) {
        return find(sources, javaFiles, TableNaming.DEFAULT);
    }

    /** 見つけた型。エンティティはテーブル名の作り方の設定をすべてのファイルから探してから、テーブル名にする */
    private record Found(String name, String base, Library library, String relativePath, boolean mapper,
                         String entity, String entityPackage, Set<String> declaredMethods) {
    }

    /** @param naming application.yml などから読んだ、MyBatis-Plus のテーブル名の作り方の設定 */
    public static Result find(JavaSources sources, List<Path> javaFiles, TableNaming naming) {
        List<Found> found = new ArrayList<>();
        List<String> examples = new ArrayList<>();
        Set<String> wrapperTables = new TreeSet<>();
        String wrapperUnknown = null;
        String namingInCode = null;
        for (Path file : javaFiles) {
            String text = sources.textOnce(file);
            // MyBatis Generator は Example のクラスの中に GeneratedCriteria を作る
            if (text.contains("class GeneratedCriteria")) {
                examples.add(sources.relative(file));
            }
            if (!Library.mentionedIn(text)) {
                continue;
            }
            if (namingInCode == null && MybatisPlusTables.setsNamingInCode(text)) {
                namingInCode = "Java のコードでテーブル名の作り方を設定しています: " + sources.relative(file);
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
            Integer line = WrapperSql.collect(unit.get(), wrapperTables);
            if (line != null && wrapperUnknown == null) {
                wrapperUnknown = "Wrapper に渡した SQL のテーブルが分かりません: " + sources.relative(file) + ":" + line;
            }
            findTypes(unit.get(), sources.relative(file), found);
        }
        TableNaming effective = naming.unknown() || namingInCode == null ? naming : naming.asUnknown(namingInCode);
        List<LibraryMapper> mappers = new ArrayList<>();
        List<LibraryMapper> services = new ArrayList<>();
        for (Found f : found) {
            String table = f.library().infersTables()
                    ? MybatisPlusTables.table(sources, f.entity(), f.entityPackage(), effective) : null;
            (f.mapper() ? mappers : services).add(new LibraryMapper(f.name(), f.base(), f.library(), f.relativePath(),
                    table, f.declaredMethods()));
        }
        return new Result(List.copyOf(mappers), List.copyOf(services), List.copyOf(examples),
                wrapperUnknown != null ? null : List.copyOf(wrapperTables),
                effective.unknown() ? effective.unknownReason() : wrapperUnknown);
    }

    /** ファイルの中の、ライブラリの mapper かサービスの型を継承した型を found に足す */
    private static void findTypes(CompilationUnit unit, String relativePath, List<Found> found) {
        String pkg = unit.getPackageDeclaration().map(d -> d.getNameAsString()).orElse("");
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            String name = type.getFullyQualifiedName().orElse(pkg.isEmpty()
                    ? type.getNameAsString() : pkg + "." + type.getNameAsString());
            List<ClassOrInterfaceType> bases = new ArrayList<>(type.getExtendedTypes());
            bases.addAll(type.getImplementedTypes());
            for (ClassOrInterfaceType ext : bases) {
                String base = resolve(unit, ext.getNameWithScope());
                Library lib = Library.of(base);
                if (lib == null) {
                    continue;
                }
                String simple = base.substring(base.lastIndexOf('.') + 1);
                // mapper の型は BaseMapper、Mapper、CommonCountMapper のように Mapper で終わる
                boolean mapper = type.isInterface() && simple.endsWith("Mapper");
                if (!mapper && !simple.contains("Service")) {
                    continue;
                }
                // BaseMapper<User> のエンティティは最初の型引数、ServiceImpl<UserMapper, User> と IService<User> は最後の型引数
                List<Type> args = ext.getTypeArguments().map(List::copyOf).orElse(List.of());
                String entity = null;
                String entityPackage = null;
                if (!args.isEmpty() && args.get(mapper ? 0 : args.size() - 1) instanceof ClassOrInterfaceType t) {
                    entity = t.getNameAsString();
                    String imported = resolve(unit, entity);
                    entityPackage = imported.contains(".") ? imported.substring(0, imported.lastIndexOf('.')) : pkg;
                }
                Set<String> declared = new TreeSet<>();
                type.getMethods().forEach(m -> declared.add(m.getNameAsString()));
                found.add(new Found(name, base, lib, relativePath, mapper, entity, entityPackage, Set.copyOf(declared)));
                break;
            }
        }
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
            if (!imp.isStatic() && imp.isAsterisk() && Library.isLibraryPackage(imp.getNameAsString())) {
                return imp.getNameAsString() + "." + name;
            }
        }
        return name;
    }
}
