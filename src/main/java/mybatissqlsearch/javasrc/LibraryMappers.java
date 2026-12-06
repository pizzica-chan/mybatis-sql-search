package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
        // mybatis-plus-join の MPJBaseMapper は BaseMapper を継承し、ほかのテーブルと結合する文（selectJoinList など）も作る
        add("com.github.yulichang.", "MyBatis-Plus-Join", "selectJoinList");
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
     * @param table   ライブラリが作る文が使うテーブルを、エンティティから推定した名前（小文字）。推定できなければ null
     * @param declaredMethods mapper に書いたメソッドの名前。ライブラリが作る文のメソッドではない
     */
    public record LibraryMapper(String mapper, String base, String library, String relativePath, String table,
                                Set<String> declaredMethods) {
    }

    /**
     * MyBatis-Plus がエンティティからテーブル名を作る設定（application.yml の mybatis-plus.global-config.db-config）。
     *
     * @param prefix    table-prefix
     * @param underline table-underline（クラス名を小文字とアンダースコアにする）
     * @param schema    schema（テーブル名の前に「schema.」を付ける）
     * @param unknownReason テーブル名を推定できない理由（table-format を書いた、設定ファイルによって値が違う など）。
     *                      推定できるときは null
     */
    public record TableNaming(String prefix, boolean underline, String schema, String unknownReason) {
        public static final TableNaming DEFAULT = new TableNaming("", true, "", null);

        public boolean unknown() {
            return unknownReason != null;
        }

        TableNaming asUnknown(String reason) {
            return new TableNaming(prefix, underline, schema, reason);
        }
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

    /**
     * MyBatis-Plus の BaseMapper が作る文のメソッド。3.0 のブランチの BaseMapper のメソッドに、古いバージョンの selectBatchIds と
     * deleteBatchIds を足した。SqlInjector で足したメソッドは、どのテーブルを使うか分からないので入れない
     */
    private static final Set<String> MYBATIS_PLUS_METHODS = Set.of("insert", "insertOrUpdate", "deleteById",
            "deleteByMap", "delete", "deleteByIds", "deleteBatchIds", "updateById", "update", "selectById",
            "selectByIds", "selectBatchIds", "selectByMap", "selectOne", "exists", "selectCount", "selectList",
            "selectMaps", "selectObjs", "selectPage", "selectMapsPage", "selectWithCursor");

    /** Wrapper の、条件の値に副問い合わせの SQL を書くメソッド（inSql("id", "select ...")）。SQL は最後の引数 */
    private static final Set<String> WRAPPER_SUBQUERY = Set.of("inSql", "notInSql", "eqSql", "gtSql", "geSql",
            "ltSql", "leSql");
    /** Wrapper の、SQL の断片をそのまま足すメソッド */
    private static final Set<String> WRAPPER_SQL = Set.of("exists", "notExists", "apply", "last", "first", "having",
            "setSql");
    /** テーブル名の作り方を Java のコードで変える、MyBatis-Plus の設定と部品 */
    private static final Pattern NAMING_IN_CODE = Pattern.compile(
            "\\b(?:setTablePrefix|setTableFormat|setTableUnderline)\\s*\\(|DynamicTableName|TableNameHandler");

    /** ライブラリが mapper ごとに作る文のメソッドの名前。テーブルを推定するライブラリ（MyBatis-Plus）のものだけを返す */
    public static Set<String> generatedMethods(String library) {
        return library.equals("MyBatis-Plus") ? MYBATIS_PLUS_METHODS : Set.of();
    }

    private LibraryMappers() {
    }

    public static Result find(JavaSources sources, List<Path> javaFiles) {
        return find(sources, javaFiles, TableNaming.DEFAULT);
    }

    /** 見つけた型。エンティティはテーブル名の作り方の設定をすべてのファイルから探してから、テーブル名にする */
    private record Found(String name, String base, String library, String relativePath, boolean mapper,
                         String entity, String entityPackage, Set<String> declaredMethods) {
    }

    public static Result find(JavaSources sources, List<Path> javaFiles, TableNaming naming) {
        List<Found> found = new ArrayList<>();
        List<String> examples = new ArrayList<>();
        Set<String> wrapperTables = new TreeSet<>();
        String wrapperUnknown = null;
        String namingInCode = null;
        for (Path file : javaFiles) {
            String text = sources.textOnce(file);
            boolean library = LIBRARIES.keySet().stream().anyMatch(p -> text.contains(p.substring(0, p.length() - 1)));
            // MyBatis Generator は Example のクラスの中に GeneratedCriteria を作る
            boolean example = text.contains("class GeneratedCriteria");
            if (example) {
                examples.add(sources.relative(file));
            }
            if (!library) {
                continue;
            }
            if (namingInCode == null && (NAMING_IN_CODE.matcher(text).find()
                    || text.contains("DbConfig") && text.contains("setSchema("))) {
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
            Integer line = wrapperSql(unit.get(), wrapperTables);
            if (line != null && wrapperUnknown == null) {
                wrapperUnknown = "Wrapper に渡した SQL のテーブルが分かりません: " + sources.relative(file) + ":" + line;
            }
            String pkg = unit.get().getPackageDeclaration().map(d -> d.getNameAsString()).orElse("");
            for (ClassOrInterfaceDeclaration type : unit.get().findAll(ClassOrInterfaceDeclaration.class)) {
                String name = type.getFullyQualifiedName().orElse(pkg.isEmpty()
                        ? type.getNameAsString() : pkg + "." + type.getNameAsString());
                List<ClassOrInterfaceType> bases = new ArrayList<>(type.getExtendedTypes());
                bases.addAll(type.getImplementedTypes());
                for (ClassOrInterfaceType ext : bases) {
                    String base = resolve(unit.get(), ext.getNameWithScope());
                    String lib = libraryOf(base);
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
                        String imported = resolve(unit.get(), entity);
                        entityPackage = imported.contains(".") ? imported.substring(0, imported.lastIndexOf('.')) : pkg;
                    }
                    Set<String> declared = new TreeSet<>();
                    type.getMethods().forEach(m -> declared.add(m.getNameAsString()));
                    found.add(new Found(name, base, lib, sources.relative(file), mapper, entity, entityPackage,
                            Set.copyOf(declared)));
                    break;
                }
            }
        }
        TableNaming effective = naming.unknown() || namingInCode == null ? naming : naming.asUnknown(namingInCode);
        List<LibraryMapper> mappers = new ArrayList<>();
        List<LibraryMapper> services = new ArrayList<>();
        for (Found f : found) {
            String table = table(sources, f, effective);
            (f.mapper() ? mappers : services).add(new LibraryMapper(f.name(), f.base(), f.library(), f.relativePath(),
                    table, f.declaredMethods()));
        }
        return new Result(List.copyOf(mappers), List.copyOf(services), List.copyOf(examples),
                wrapperUnknown != null ? null : List.copyOf(wrapperTables),
                effective.unknown() ? effective.unknownReason() : wrapperUnknown);
    }

    /**
     * ライブラリが作る文が使うテーブルを、型引数のエンティティから MyBatis-Plus と同じ規則で推定する。
     * エンティティの @TableName の値か、無ければクラス名を小文字とアンダースコアにした名前（UserInfo なら user_info）に、
     * table-prefix を付ける（@TableName に名前を書いたときは keepGlobalPrefix = true のときだけ）。
     * schema（@TableName の schema か、application.yml などの schema）があれば、前に「schema.」を付ける。
     * MyBatis-Plus のほかのライブラリと、エンティティのソースが無いときは null
     */
    private static String table(JavaSources sources, Found f, TableNaming naming) {
        if (!f.library().equals("MyBatis-Plus") || naming.unknown() || f.entity() == null) {
            return null;
        }
        Optional<JavaSources.TypeLocation> loc;
        try {
            loc = sources.findType(f.entity(), f.entityPackage());
        } catch (RuntimeException | StackOverflowError e) {
            return null;
        }
        if (loc.isEmpty()) {
            return null;
        }
        TypeDeclaration<?> entity = loc.get().type();
        String value = null;
        String schema = null;
        boolean keepPrefix = false;
        for (AnnotationExpr a : entity.getAnnotations()) {
            String an = a.getNameAsString();
            if (!an.equals("TableName") && !an.endsWith(".TableName")) {
                continue;
            }
            Expression v = null;
            Expression s = null;
            if (a instanceof SingleMemberAnnotationExpr single) {
                v = single.getMemberValue();
            } else if (a instanceof NormalAnnotationExpr normal) {
                for (MemberValuePair pair : normal.getPairs()) {
                    switch (pair.getNameAsString()) {
                        case "value" -> v = pair.getValue();
                        case "schema" -> s = pair.getValue();
                        case "keepGlobalPrefix" -> {
                            if (!(pair.getValue() instanceof BooleanLiteralExpr b)) {
                                return null;
                            }
                            keepPrefix = b.getValue();
                        }
                        default -> {
                        }
                    }
                }
            }
            // 定数や ${...} で書いた名前は推定しない
            if (v != null) {
                value = literal(v);
                if (value == null) {
                    return null;
                }
            }
            if (s != null) {
                schema = literal(s);
                if (schema == null) {
                    return null;
                }
            }
        }
        String name;
        boolean prefix = true;
        if (value != null && !value.isEmpty()) {
            name = value;
            prefix = keepPrefix;
        } else {
            name = naming.underline() ? camelToUnderline(entity.getNameAsString()) : entity.getNameAsString();
        }
        if (prefix && !naming.prefix().isBlank()) {
            name = naming.prefix() + name;
        }
        if (schema == null || schema.isEmpty()) {
            schema = naming.schema().trim();
        }
        if (!schema.isEmpty()) {
            name = schema + "." + name;
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /** 文字列のリテラルの値（前後の空白を除く）。リテラルでないか、${...} を含めば null */
    private static String literal(Expression e) {
        if (!(e instanceof StringLiteralExpr str) || str.getValue().contains("${")) {
            return null;
        }
        return str.getValue().trim();
    }

    /**
     * Wrapper に書いた SQL（inSql の副問い合わせ、apply や exists の SQL）の、from と join の後ろのテーブルを集める。
     * テーブルの分からない SQL があれば、最初のものの行を返す（無ければ null）。変数に入れた SQL を inSql などに渡したときと、
     * 「"select id from " + table」のようにテーブル名を足して組み立てたときが当たる
     */
    private static Integer wrapperSql(CompilationUnit unit, Set<String> tables) {
        Integer unknown = null;
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            String name = call.getNameAsString();
            boolean subquery = WRAPPER_SUBQUERY.contains(name);
            if (!subquery && !WRAPPER_SQL.contains(name) || call.getArguments().isEmpty()) {
                continue;
            }
            StringBuilder sql = new StringBuilder();
            boolean anyLiteral = false;
            for (Expression arg : call.getArguments()) {
                anyLiteral |= appendSql(arg, sql);
                sql.append(' ');
            }
            if (subquery && !appendSql(call.getArguments().getLast().get(), new StringBuilder())) {
                // inSql("id", sql) の SQL を変数で渡した
                unknown = unknown != null ? unknown : line(call);
            } else if (!anyLiteral && (name.equals("exists") || name.equals("notExists"))
                    && call.getScope().map(Node::toString).orElse("").contains("rapper")) {
                // wrapper.exists(sql)。Files.exists(path) のようなほかの exists は除く
                unknown = unknown != null ? unknown : line(call);
            }
            if (!sqlTables(sql.toString(), tables)) {
                unknown = unknown != null ? unknown : line(call);
            }
        }
        return unknown;
    }

    private static int line(Node node) {
        return node.getBegin().map(p -> p.line).orElse(0);
    }

    /** 文字列のリテラルと、その + でつないだ式の文字列を足す。リテラルでない部分は \0 にする。リテラルがあれば true */
    private static boolean appendSql(Expression e, StringBuilder sb) {
        if (e instanceof StringLiteralExpr s) {
            sb.append(s.asString());
            return true;
        }
        if (e instanceof TextBlockLiteralExpr t) {
            sb.append(t.asString());
            return true;
        }
        if (e instanceof EnclosedExpr en) {
            return appendSql(en.getInner(), sb);
        }
        if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS) {
            boolean left = appendSql(b.getLeft(), sb);
            boolean right = appendSql(b.getRight(), sb);
            return left || right;
        }
        sb.append('\0');
        return false;
    }

    private static final Pattern FROM_JOIN = Pattern.compile("(?<![\\p{L}\\p{N}_$])(from|join)(?![\\p{L}\\p{N}_$])",
            Pattern.CASE_INSENSITIVE);
    private static final String IDENT = "[`\"\\[]?[\\p{L}_][\\p{L}\\p{N}_$]*[`\"\\]]?";
    private static final Pattern TABLE = Pattern.compile("\\s*(" + IDENT + "(?:\\." + IDENT + ")?)");
    private static final Pattern ALIAS = Pattern.compile("\\s+(?:as\\s+)?([\\p{L}_][\\p{L}\\p{N}_$]*)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMA = Pattern.compile("\\s*,");
    private static final Pattern SUBQUERY = Pattern.compile("\\s*\\(");
    /** テーブル名の後ろに続いても、別名ではない語 */
    private static final Set<String> NOT_ALIAS = Set.of("where", "join", "left", "right", "inner", "outer", "cross",
            "full", "natural", "on", "using", "group", "order", "having", "limit", "offset", "union", "except",
            "intersect", "minus", "for", "lock", "window", "fetch", "set", "values", "select", "straight_join");

    /**
     * SQL の断片の from と join の後ろのテーブル名（from a, b の b も）を小文字で集める。from (select ...) は中の SQL で集める。
     * from や join の後ろがテーブル名でない（${table}、#{...}、組み立てた部分）ときは false
     */
    static boolean sqlTables(String sql, Set<String> tables) {
        boolean known = true;
        Matcher m = FROM_JOIN.matcher(sql);
        int pos = 0;
        while (pos < sql.length() && m.find(pos)) {
            boolean from = m.group(1).equalsIgnoreCase("from");
            int i = m.end();
            pos = i;
            while (true) {
                if (SUBQUERY.matcher(sql).region(i, sql.length()).lookingAt()) {
                    break;
                }
                Matcher t = TABLE.matcher(sql).region(i, sql.length());
                if (!t.lookingAt()) {
                    known = false;
                    break;
                }
                tables.add(t.group(1).replaceAll("[`\"\\[\\]]", "").toLowerCase(Locale.ROOT));
                i = t.end();
                pos = i;
                if (!from) {
                    break;
                }
                Matcher alias = ALIAS.matcher(sql).region(i, sql.length());
                if (alias.lookingAt() && !NOT_ALIAS.contains(alias.group(1).toLowerCase(Locale.ROOT))) {
                    i = alias.end();
                }
                Matcher comma = COMMA.matcher(sql).region(i, sql.length());
                if (!comma.lookingAt()) {
                    break;
                }
                i = comma.end();
            }
        }
        return known;
    }

    /** MyBatis-Plus の StringUtils.camelToUnderline と同じく、2 文字目からの大文字の前に _ を入れて小文字にする */
    static String camelToUnderline(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c) && i > 0) {
                sb.append('_');
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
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
