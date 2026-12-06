package mybatissqlsearch.core;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import mybatissqlsearch.javasrc.CallerFinder;
import mybatissqlsearch.javasrc.JavaMapperReader;
import mybatissqlsearch.javasrc.VariableTracer;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.javasrc.LibraryMappers;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import mybatissqlsearch.model.UnresolvedCall;
import mybatissqlsearch.model.XmlBean;
import mybatissqlsearch.sql.SqlAnalyzer;
import mybatissqlsearch.xml.XNode;
import mybatissqlsearch.xml.XmlLoader;
import org.xml.sax.SAXParseException;

/**
 * フォルダの下にある mapper XML と、MyBatis のアノテーションを書いた Java のソースを読み、すべての文を SQL に展開する。
 *
 * <p>読む順番は次のとおり。
 * <ol>
 *   <li>mybatis-config.xml、application.properties、application.yml から、${...} を置き換える値を読む</li>
 *   <li>すべての mapper XML の sql 要素を集める（ほかの mapper の sql 要素も include できるため）</li>
 *   <li>mapper XML の文と、Java のアノテーションの文を SQL に展開する</li>
 *   <li>展開した SQL を構文解析して、テーブルと列を取り出す（並列に行う）</li>
 * </ol>
 */
public final class MapperScanner {

    private static final Set<String> STATEMENT_TAGS = Set.of("select", "insert", "update", "delete");
    /** 読まないフォルダ。target などのビルドの出力には、ソースと同じ mapper XML のコピーがあるため読まない。 */
    private static final Set<String> SKIP_DIRS = Set.of(
            ".git", ".svn", ".hg", "node_modules", ".idea", ".gradle", ".vscode", ".settings");

    /**
     * ビルドの出力のフォルダの名前。ソースのフォルダ（src）の中では、パッケージの名前（com.example.batch.out など）
     * やリソースのフォルダの名前のことがあるので読む
     */
    private static final Set<String> OUTPUT_DIRS = Set.of("target", "build", "bin", "out");
    private static final Pattern MAPPER_ROOT = Pattern.compile("<mapper[\\s>]");
    private static final Pattern CONFIG_ROOT = Pattern.compile("<configuration[\\s>]");
    private static final Pattern SQL_MAP_ROOT = Pattern.compile("<sqlMap[\\s>]");
    private static final Pattern MAPPER_DOCTYPE = Pattern.compile("<!DOCTYPE\\s+mapper[\\s>]");
    private static final Pattern XML_ENCODING = Pattern.compile(
            "^\\s*<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9._:-]+)[\"']");

    private record Mapper(Path file, String relativePath, String namespace, XNode root, String[] lines) {
    }

    private record Files3(List<Path> xml, List<Path> java, List<Path> properties, List<String> failed,
                          List<Path> kotlin) {
        List<Path> all() {
            List<Path> all = new ArrayList<>(xml);
            all.addAll(java);
            all.addAll(properties);
            return List.copyOf(all);
        }
    }

    private MapperScanner() {
    }

    /**
     * @param root     読み込むフォルダ
     * @param progress 読み込みの進み具合を受け取る。不要なら null
     */
    public static LoadResult load(Path root, Consumer<String> progress) throws IOException {
        return load(root, progress, true);
    }

    /**
     * @param traceVariables SQL に残った ${...} の値を、呼び出し元からたどるか。たどらなければ、文の variables は空
     */
    public static LoadResult load(Path root, Consumer<String> progress, boolean traceVariables) throws IOException {
        Consumer<String> report = progress == null ? s -> { } : progress;
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        Files3 files = findFiles(root);
        warnings.addAll(files.failed());
        if (!files.kotlin().isEmpty()) {
            warnings.add("Kotlin のソース（.kt）が " + files.kotlin().size() + " 個あります（"
                    + root.relativize(files.kotlin().get(0)) + (files.kotlin().size() > 1 ? " ほか" : "")
                    + "）。Kotlin のソースは読まないので、その中に書いた mapper の SQL と、mapper の呼び出しは、"
                    + "一覧、呼び出し元、影響範囲に出ません");
        }

        ConfigProperties config = new ConfigProperties(root, files.properties(), warnings::add);
        List<Mapper> mappers = new ArrayList<>();
        List<XmlBean> xmlBeans = new ArrayList<>();
        int count = 0;
        for (Path file : files.xml()) {
            count++;
            if (count % 20 == 0 || count == files.xml().size()) {
                report.accept("XML を読み込み中: " + count + " / " + files.xml().size());
            }
            Mapper mapper = readXml(root, file, config, warnings, xmlBeans);
            if (mapper != null) {
                mappers.add(mapper);
            }
        }
        config.readSpringBoot();

        Map<String, List<SqlResolver.Fragment>> fragments = collectFragments(mappers, warnings);
        SqlResolver resolver = new SqlResolver(fragments, config.values(), warnings::add);

        List<ResolvedStatement> resolved = new ArrayList<>();
        for (Mapper mapper : mappers) {
            resolveMapper(mapper, resolver, resolved, warnings);
        }

        report.accept("Java のソースを読み込み中");
        JavaSources sources = new JavaSources(root, files.java(), warnings::add);
        JavaMapperReader javaReader = new JavaMapperReader(sources, resolver, warnings::add);
        List<ResolvedStatement> fromJava = javaReader.read(files.java(), n -> report.accept(
                "Java のソースを読み込み中: " + n + " / " + files.java().size()));
        resolved.addAll(fromJava);

        LibraryMappers.Result library = LibraryMappers.find(sources, files.java());
        warnLibraryMappers(library, warnings);

        report.accept("呼び出し元を探し中");
        List<String[]> ids = resolved.stream().map(r -> new String[] {r.namespace(), r.id()}).toList();
        CallerFinder finder = new CallerFinder(sources, ids);
        finder.addLibraryMappers(library.mappers().stream().map(LibraryMappers.LibraryMapper::mapper).toList());
        Map<String, List<Caller>> found = finder.find(files.java(), n -> report.accept(
                "呼び出し元を探し中: " + n + " / " + files.java().size()));
        List<UnresolvedCall> unresolved = unresolvedCalls(finder.unresolvedCalls(), library, warnings);
        // resultMap のネストした select で実行する文には、それを実行する文の呼び出し元を足す
        List<NestedSelects.Xml> xmls = mappers.stream()
                .map(m -> new NestedSelects.Xml(m.file(), m.relativePath(), m.namespace(), m.root(), m.lines())).toList();
        NestedSelects.Result nested = NestedSelects.addCallers(xmls, resolved, found, warnings);

        warnDuplicates(resolved, warnings);

        // SQL に残った ${...} の値を、呼び出し元からたどる
        if (traceVariables) {
            report.accept("${...} の値をたどり中");
        }
        VariableTracer tracer = new VariableTracer(sources);
        Map<ResolvedStatement, List<SqlVariable>> variables = new IdentityHashMap<>();
        for (ResolvedStatement r : resolved) {
            if (traceVariables && r.resolved().annotated().contains("${")) {
                variables.put(r, tracer.trace(r.namespace(), r.id(), r.resolved().annotated(),
                        nested.callers().getOrDefault(qualify(r.namespace(), r.id()), List.of()),
                        javaReader.providerMethod(r)));
            }
        }

        report.accept("SQL を構文解析中: " + resolved.size() + " 件");
        List<SqlStatement> statements = resolved.parallelStream()
                .map(r -> analyze(r, nested.callers().getOrDefault(qualify(r.namespace(), r.id()), List.of()),
                        nested.runBy().getOrDefault(qualify(r.namespace(), r.id()), List.of()),
                        variables.getOrDefault(r, List.of())))
                .toList();

        report.accept("読み込み完了");
        return new LoadResult(root, statements, mappers.size(), javaReader.mapperFileCount(),
                new ArrayList<>(warnings), List.copyOf(files.java()), List.copyOf(xmlBeans), files.all(), unresolved,
                library.exampleClasses().size(), files.kotlin().size());
    }

    /** ライブラリの型を継承した mapper と、MyBatis Generator の Example のクラスがあれば、読めない部分があることを警告する */
    private static void warnLibraryMappers(LibraryMappers.Result library, List<String> warnings) {
        Map<String, List<LibraryMappers.LibraryMapper>> byLibrary = new LinkedHashMap<>();
        for (LibraryMappers.LibraryMapper m : library.mappers()) {
            byLibrary.computeIfAbsent(m.library(), k -> new ArrayList<>()).add(m);
        }
        byLibrary.forEach((name, list) -> warnings.add(name + " の型を継承した mapper が " + list.size() + " 個あります（"
                + list.stream().limit(3).map(m -> simpleName(m.mapper())).collect(Collectors.joining("、"))
                + (list.size() > 3 ? " ほか" : "") + "）。継承するだけでライブラリが作る文（"
                + LibraryMappers.exampleMethod(name) + " など）は、"
                + "SQL がソースに無いので、一覧と CRUD 表に出ません。この文を呼んでいる所は、「SQL の見つからない mapper の呼び出し」"
                + "の警告に出します"));
        if (!library.exampleClasses().isEmpty()) {
            warnings.add("MyBatis Generator の Example のクラスが " + library.exampleClasses().size() + " 個あります（"
                    + library.exampleClasses().get(0) + (library.exampleClasses().size() > 1 ? " ほか" : "")
                    + "）。Example で組み立てる条件（andNameEqualTo など）の列は、SQL には ${criterion.condition} としか"
                    + "書かれないので、列の検索と列の使われ方の表に出ません");
        }
    }

    private static String simpleName(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /**
     * SQL の見つからない mapper の呼び出しを、mapper ごとにまとめて警告に出し、画面で数えるために返す。
     * キーは「namespace#メソッド名」か、SqlSession に渡した文の id
     */
    private static List<UnresolvedCall> unresolvedCalls(Map<String, List<Caller>> calls, LibraryMappers.Result library,
                                                        List<String> warnings) {
        List<UnresolvedCall> out = new ArrayList<>();
        for (Map.Entry<String, List<Caller>> e : calls.entrySet()) {
            String key = e.getKey();
            int hash = key.indexOf('#');
            boolean stringId = hash < 0;
            int split = stringId ? key.lastIndexOf('.') : hash;
            out.add(new UnresolvedCall(key.substring(0, split), key.substring(split + 1), stringId,
                    List.copyOf(e.getValue())));
        }
        Map<String, String> libraryOf = new HashMap<>();
        for (LibraryMappers.LibraryMapper m : library.mappers()) {
            libraryOf.put(m.mapper(), m.library() + " の " + simpleName(m.base()));
        }
        Map<String, List<UnresolvedCall>> byMapper = new LinkedHashMap<>();
        for (UnresolvedCall u : out) {
            byMapper.computeIfAbsent((u.stringId() ? "id:" : "") + u.namespace(), k -> new ArrayList<>()).add(u);
        }
        for (List<UnresolvedCall> list : byMapper.values()) {
            UnresolvedCall first = list.get(0);
            List<Caller> sites = list.stream().flatMap(u -> u.callers().stream()).toList();
            String methods = list.stream().limit(5).map(UnresolvedCall::method).collect(Collectors.joining("、"))
                    + (list.size() > 5 ? " ほか " + (list.size() - 5) + " 個" : "");
            String where = sites.stream().limit(3).map(c -> c.relativePath() + ":" + c.line())
                    .collect(Collectors.joining("、")) + (sites.size() > 3 ? " ほか" : "");
            String base = libraryOf.get(first.namespace());
            String reason = first.stringId()
                    ? "jar の中の mapper の文か、id の誤りかもしれません"
                    : base != null ? simpleName(first.namespace()) + " は " + base + " を継承しているので、ライブラリが起動時に作る文です"
                    : "ライブラリが作る文か、jar の中の mapper の文かもしれません";
            warnings.add((first.stringId()
                    ? "SQL の見つからない文の id: " + first.namespace() + " の " + methods + " を SqlSession に渡しています"
                    : "SQL の見つからない mapper の呼び出し: " + simpleName(first.namespace()) + " の " + methods
                            + " を呼んでいます")
                    + "（" + sites.size() + " か所: " + where + "）。" + reason
                    + "。この呼び出しで使うテーブルは、検索と CRUD 表に出ません");
        }
        return List.copyOf(out);
    }

    private static String qualify(String namespace, String id) {
        return namespace == null || namespace.isEmpty() ? id : namespace + "." + id;
    }

    private static SqlStatement analyze(ResolvedStatement r, List<Caller> callers, List<String> runBy,
                                        List<SqlVariable> variables) {
        SqlResolver.Resolved sql = r.resolved();
        SqlAnalysis analysis;
        try {
            analysis = SqlAnalyzer.analyze(sql.variants(), sql.plain(), r.type());
        } catch (RuntimeException | StackOverflowError e) {
            // 1 つの文の解析に失敗しても、ほかの文は読み込めるようにする
            analysis = new SqlAnalysis(false, false, "解析中にエラーが起きました: " + e, 0, 0, Map.of(), Map.of());
        }
        // selectKey の SQL（シーケンスや採番のテーブル）も、検索とテーブルの一覧に含める
        String searchText = SqlText.collapse(sql.plain());
        List<String> notes = new ArrayList<>(r.notes());
        // <select>${sql}</select> のように SQL の全体を受け取る文は、呼び出し元が渡す SQL からテーブルと列を取り出す
        List<String> passed = wholeSqlValues(sql.plain(), variables);
        if (!passed.isEmpty()) {
            boolean replaced = false;
            try {
                SqlAnalysis fromCallers = SqlAnalyzer.analyze(passed, String.join("\n", passed), r.type());
                if (!fromCallers.tables().isEmpty()) {
                    analysis = fromCallers;
                    replaced = true;
                }
            } catch (RuntimeException | StackOverflowError e) {
                // 呼び出し元の SQL を解析できなければ、元の結果のまま
            }
            searchText += "\n" + String.join("\n", passed);
            notes.add("SQL の全体を ${...} で受け取る文です。呼び出し元が渡す SQL（" + passed.size() + " 通り）を検索の対象にし"
                    + (replaced ? "、テーブルと列もその SQL から取り出しました" : "ました（その SQL からはテーブルを取り出せませんでした）")
                    + "。値の決まらない呼び出し元の SQL は含みません。");
        }
        for (String key : selectKeys(sql.annotated())) {
            searchText += "\n" + key;
            analysis = withSelectKey(analysis, key);
        }
        return new SqlStatement(r.file(), r.relativePath(), r.namespace(), r.id(), r.type(), r.databaseId(),
                r.source(), r.startLine(), r.endLine(), sql.annotated(), sql.plain(),
                searchText, r.raw(), List.copyOf(notes), analysis, List.copyOf(callers),
                List.copyOf(runBy), List.copyOf(variables));
    }

    /** SQL の全体が 1 つの ${...} のとき、呼び出し元がそこに渡す SQL（ソースから値が決まるものだけ。最大 50 通り） */
    static List<String> wholeSqlValues(String plain, List<SqlVariable> variables) {
        Matcher m = WHOLE_VARIABLE.matcher(plain.strip());
        if (!m.matches()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (SqlVariable v : variables) {
            if (!v.name().equals(m.group(1).strip())) {
                continue;
            }
            for (SqlVariable.Site site : v.sites()) {
                if (site.kind() == SqlVariable.Kind.CONSTANT) {
                    for (String value : site.values()) {
                        if (!value.isBlank() && values.size() < 50) {
                            values.add(value);
                        }
                    }
                }
            }
        }
        return List.copyOf(values);
    }

    private static final Pattern WHOLE_VARIABLE = Pattern.compile("\\$\\{([^}]+)\\}");

    /** 条件付きの SQL に残した selectKey のコメント（mapper XML の selectKey と @SelectKey）の SQL */
    private static final Pattern SELECT_KEY = Pattern.compile("/\\*SELECTKEY[^:]*: (.*?)\\*/");

    static List<String> selectKeys(String annotated) {
        List<String> list = new ArrayList<>();
        Matcher m = SELECT_KEY.matcher(annotated);
        while (m.find()) {
            String sql = m.group(1).replace("* /", "*/").trim();
            if (!sql.isEmpty()) {
                list.add(sql);
            }
        }
        return list;
    }

    /** selectKey の SQL が読むテーブルと列を、文の解析の結果に足す */
    private static SqlAnalysis withSelectKey(SqlAnalysis analysis, String key) {
        SqlAnalysis k;
        try {
            k = SqlAnalyzer.analyze(List.of(key), key, "SELECT");
        } catch (RuntimeException | StackOverflowError e) {
            return analysis;
        }
        if (k.tables().isEmpty() && k.columns().isEmpty()) {
            return analysis;
        }
        Map<String, Set<SqlAnalysis.Op>> tables = new LinkedHashMap<>();
        analysis.tables().forEach((t, ops) -> tables.computeIfAbsent(t, x -> java.util.EnumSet.noneOf(SqlAnalysis.Op.class))
                .addAll(ops));
        k.tables().forEach((t, ops) -> tables.computeIfAbsent(t, x -> java.util.EnumSet.noneOf(SqlAnalysis.Op.class))
                .addAll(ops));
        Map<String, Set<SqlAnalysis.Clause>> columns = new LinkedHashMap<>();
        analysis.columns().forEach((c, cl) -> columns.computeIfAbsent(c, x -> java.util.EnumSet.noneOf(SqlAnalysis.Clause.class))
                .addAll(cl));
        k.columns().forEach((c, cl) -> columns.computeIfAbsent(c, x -> java.util.EnumSet.noneOf(SqlAnalysis.Clause.class))
                .addAll(cl));
        return new SqlAnalysis(analysis.parsed(), analysis.heuristic(), analysis.error(), analysis.variants(),
                analysis.failed(), tables, columns);
    }

    /** mapper XML なら読み込んで返す。mybatis-config.xml なら properties を読んで null を返す。 */
    private static Mapper readXml(Path root, Path file, ConfigProperties config, List<String> warnings,
                                  List<XmlBean> xmlBeans) {
        String relative = root.relativize(file).toString();
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            warnings.add(relative + ": 読み込めません: " + e.getMessage());
            return null;
        }
        String text = decode(bytes);
        boolean isMapper = MAPPER_ROOT.matcher(text).find();
        boolean isConfig = CONFIG_ROOT.matcher(text).find();
        if (!isMapper && !isConfig) {
            if (SQL_MAP_ROOT.matcher(text).find()) {
                warnings.add(relative + ": iBATIS 2 の SQL マップ（sqlMap）なので読みません。読むのは MyBatis 3 の mapper XML です");
            }
            if (SpringXmlBeans.BEANS_ROOT.matcher(text).find()) {
                xmlBeans.addAll(SpringXmlBeans.read(bytes));
                config.readSpringXml(bytes);
            }
            return null;
        }
        XNode node;
        try {
            node = XmlLoader.parseText(text, file.toUri().toString());
        } catch (SAXParseException e) {
            if (isMapper) {
                warnings.add(relative + ":" + e.getLineNumber() + ": XML として解析できません: " + e.getMessage());
            }
            return null;
        } catch (Exception e) {
            if (isMapper) {
                warnings.add(relative + ": XML として解析できません: " + e.getMessage());
            }
            return null;
        }
        if (node == null) {
            return null;
        }
        if ("configuration".equals(node.name())) {
            config.readConfiguration(node, relative);
            return null;
        }
        if (!"mapper".equals(node.name())) {
            return null;
        }
        if (!MAPPER_DOCTYPE.matcher(text).find()) {
            warnings.add(relative + ": DOCTYPE がありません。MyBatis は mapper XML を DTD で検証するので、"
                    + "DOCTYPE の無いファイルは読み込みでエラーになります");
        }
        String namespace = node.attr("namespace") == null ? "" : node.attr("namespace").trim();
        if (namespace.isEmpty()) {
            warnings.add(relative + ": mapper の namespace がありません。MyBatis では読み込みでエラーになります");
        }
        return new Mapper(file, relative, namespace, node, text.split("\\r\\n|\\n|\\r", -1));
    }

    private static Map<String, List<SqlResolver.Fragment>> collectFragments(List<Mapper> mappers,
                                                                            List<String> warnings) {
        Map<String, List<SqlResolver.Fragment>> fragments = new HashMap<>();
        for (Mapper mapper : mappers) {
            for (XNode sql : mapper.root().childElements("sql")) {
                String id = sql.attr("id");
                if (id == null) {
                    continue;
                }
                String key = mapper.namespace().isEmpty() ? id : mapper.namespace() + "." + id;
                String databaseId = attr(sql, "databaseId");
                String location = mapper.relativePath() + ":" + sql.startLine();
                List<SqlResolver.Fragment> list = fragments.computeIfAbsent(key, k -> new ArrayList<>());
                SqlResolver.Fragment same = list.stream()
                        .filter(f -> f.databaseId().equals(databaseId)).findFirst().orElse(null);
                if (same != null) {
                    warnings.add(location + ": sql の id が重複しています（" + same.location() + " を使います）: " + key
                            + (databaseId.isEmpty() ? "" : " databaseId=" + databaseId));
                    continue;
                }
                list.add(new SqlResolver.Fragment(mapper.namespace(), sql, databaseId, location));
            }
        }
        return fragments;
    }

    private static void resolveMapper(Mapper mapper, SqlResolver resolver, List<ResolvedStatement> out,
                                      List<String> warnings) {
        for (XNode child : mapper.root().children()) {
            if (child.isText() || !STATEMENT_TAGS.contains(child.name())) {
                continue;
            }
            String id = attr(child, "id");
            String databaseId = attr(child, "databaseId");
            int startLine = findStartLine(mapper.lines(), child.startLine(), child.name());
            String location = mapper.relativePath() + ":" + startLine;
            List<String> notes = new ArrayList<>();
            String lang = attr(child, "lang");
            if (!lang.isEmpty() && !lang.equalsIgnoreCase("xml")
                    && !lang.equals("org.apache.ibatis.scripting.xmltags.XMLLanguageDriver")) {
                notes.add("lang=\"" + lang + "\" が指定されています。MyBatis の XML の動的 SQL として展開しました。");
            }
            if ("CALLABLE".equalsIgnoreCase(attr(child, "statementType"))) {
                notes.add("ストアドプロシージャの呼び出し（statementType=\"CALLABLE\"）です。");
            }
            SqlResolver.Resolved resolved;
            try {
                resolved = resolver.resolve(mapper.namespace(), child, location, databaseId);
            } catch (RuntimeException | StackOverflowError e) {
                // 1 つの文で失敗しても、ほかの文は読み込む
                warnings.add(location + ": " + id + " の SQL を展開できません: " + e);
                continue;
            }
            out.add(new ResolvedStatement(mapper.file(), mapper.relativePath(), mapper.namespace(), id,
                    child.name().toUpperCase(Locale.ROOT), databaseId, SqlStatement.Source.XML,
                    startLine, child.endLine(), resolved,
                    extractLines(mapper.lines(), startLine, child.endLine()), notes));
        }
    }

    /** MyBatis は同じ id と databaseId の文が 2 つあると起動できないので、警告にする。 */
    private static void warnDuplicates(List<ResolvedStatement> statements, List<String> warnings) {
        Map<String, ResolvedStatement> seen = new LinkedHashMap<>();
        for (ResolvedStatement s : statements) {
            ResolvedStatement first = seen.putIfAbsent(s.key(), s);
            if (first != null) {
                warnings.add(s.relativePath() + ":" + s.startLine() + ": 文の id が重複しています（"
                        + first.relativePath() + ":" + first.startLine() + " にもあります）: "
                        + (s.namespace().isEmpty() ? s.id() : s.namespace() + "." + s.id())
                        + (s.databaseId().isEmpty() ? "" : " databaseId=" + s.databaseId()));
            }
        }
    }

    /** 読み込むフォルダからの相対パス relative の、自分より上に src のフォルダがあるか */
    static boolean insideSource(Path relative) {
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            if (relative.getName(i).toString().equals("src")) {
                return true;
            }
        }
        return false;
    }

    private static Files3 findFiles(Path root) throws IOException {
        List<Path> xml = new ArrayList<>();
        List<Path> java = new ArrayList<>();
        List<Path> properties = new ArrayList<>();
        List<Path> kotlin = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                Path name = dir.getFileName();
                if (dir.equals(root) || name == null) {
                    return FileVisitResult.CONTINUE;
                }
                if (SKIP_DIRS.contains(name.toString())
                        || OUTPUT_DIRS.contains(name.toString()) && !insideSource(root.relativize(dir))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!attrs.isRegularFile()) {
                    return FileVisitResult.CONTINUE;
                }
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.endsWith(".xml")) {
                    xml.add(file);
                } else if (name.endsWith(".java")) {
                    java.add(file);
                } else if (name.endsWith(".kt")) {
                    kotlin.add(file);
                } else if (name.endsWith(".properties")
                        || name.startsWith("application") && (name.endsWith(".yml") || name.endsWith(".yaml"))) {
                    properties.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                failed.add(root.relativize(file) + ": 読み込めないので、中のファイルを読んでいません: " + exc.getMessage());
                return FileVisitResult.CONTINUE;
            }
        });
        Comparator<Path> byName = Comparator.comparing(Path::toString);
        xml.sort(byName);
        java.sort(byName);
        properties.sort(byName);
        kotlin.sort(byName);
        return new Files3(xml, java, properties, failed, kotlin);
    }

    /** XML 宣言の encoding に従って文字列にする。指定が無いか不明なら UTF-8 とみなす。 */
    private static final Set<String> SHIFT_JIS_NAMES = Set.of("Shift_JIS", "windows-31j");

    public static String decode(byte[] bytes) {
        int offset = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        String head = new String(bytes, offset, Math.min(200, bytes.length - offset), StandardCharsets.ISO_8859_1);
        Charset charset = StandardCharsets.UTF_8;
        Matcher m = XML_ENCODING.matcher(head);
        if (m.find()) {
            try {
                charset = Charset.forName(m.group(1));
                // Shift_JIS と宣言したファイルも、Windows で書いた機種依存文字（①、㈱、髙 など）を読めるように Windows-31J で読む
                if (SHIFT_JIS_NAMES.contains(charset.name())) {
                    charset = Charset.forName("windows-31j");
                }
            } catch (Exception ignored) {
                // 知らない文字コードは UTF-8 として読む
            }
        }
        return new String(bytes, offset, bytes.length - offset, charset);
    }

    /** SAX が返す行は開始タグの終わりの行なので、そこから上にさかのぼってタグの始まりの行を探す。 */
    private static int findStartLine(String[] lines, int tagEndLine, String tagName) {
        String open = "<" + tagName;
        for (int line = tagEndLine; line >= 1 && line > tagEndLine - 50; line--) {
            if (line <= lines.length && lines[line - 1].contains(open)) {
                return line;
            }
        }
        return tagEndLine;
    }

    private static String extractLines(String[] lines, int start, int end) {
        List<String> list = new ArrayList<>();
        for (int i = Math.max(1, start); i <= Math.min(end, lines.length); i++) {
            list.add(lines[i - 1]);
        }
        return SqlText.dedent(String.join("\n", list));
    }

    private static String attr(XNode node, String key) {
        String v = node.attr(key);
        return v == null ? "" : v.trim();
    }
}
