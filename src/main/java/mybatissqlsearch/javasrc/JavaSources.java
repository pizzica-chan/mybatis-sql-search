package mybatissqlsearch.javasrc;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * フォルダの下の Java のソース。ファイル名（クラスの単純名）で引けるようにし、必要になったファイルだけを解析する。
 * Provider クラスや定数のクラスを、名前から探すのに使う。
 */
public final class JavaSources {

    private final Path root;
    private final Map<String, List<Path>> bySimpleName = new HashMap<>();
    private final Map<Path, Optional<CompilationUnit>> parsed = new HashMap<>();
    private final Map<Path, String> texts = new HashMap<>();
    private final Map<CompilationUnit, Path> fileOf = new java.util.IdentityHashMap<>();
    private final JavaParser parser;
    private final Consumer<String> warn;

    public JavaSources(Path root, List<Path> files, Consumer<String> warn) {
        this.root = root;
        this.warn = warn;
        for (Path f : files) {
            String name = f.getFileName().toString();
            String simple = name.substring(0, name.length() - ".java".length());
            bySimpleName.computeIfAbsent(simple, k -> new ArrayList<>()).add(f);
        }
        ParserConfiguration config = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
                .setAttributeComments(false);
        this.parser = new JavaParser(config);
    }

    public Path root() {
        return root;
    }

    public String relative(Path file) {
        return root.relativize(file).toString();
    }

    /** ソースの文字列。UTF-8 として読めなければ、Windows-31J（Shift_JIS）として読む。 */
    public String text(Path file) {
        return texts.computeIfAbsent(file, f -> {
            try {
                return decode(Files.readAllBytes(f));
            } catch (IOException e) {
                warn.accept(relative(f) + ": 読み込めません: " + e.getMessage());
                return "";
            }
        });
    }

    /** ソースの文字列を、残さずに読む（すでに読んでいれば、その文字列を返す）。中身を少し調べるだけのときに使う。 */
    public String textOnce(Path file) {
        String cached = texts.get(file);
        if (cached != null) {
            return cached;
        }
        try {
            return decode(Files.readAllBytes(file));
        } catch (IOException e) {
            warn.accept(relative(file) + ": 読み込めません: " + e.getMessage());
            return "";
        }
    }

    public static String decode(byte[] bytes) {
        int offset = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
        CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return utf8.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (Exception e) {
            return new String(bytes, Charset.forName("windows-31j"));
        }
    }

    /**
     * ソースを解析する。Java 22 の名前の無い変数（catch (Exception _)、case Point(int x, _)）は、使っている JavaParser が
     * 読めないので、読めなかったときだけ、文字列とコメントの外の _ を同じ長さの名前 $ に置き換えて読み直す（行と列は変わらない）
     */
    private ParseResult<CompilationUnit> parseText(String text) {
        ParseResult<CompilationUnit> r = parser.parse(text);
        if (r.isSuccessful() || r.getProblems().stream().noneMatch(p -> p.getMessage().contains("'_' is a reserved keyword"))) {
            return r;
        }
        ParseResult<CompilationUnit> retry = parser.parse(replaceUnderscores(text));
        return retry.isSuccessful() ? retry : r;
    }

    /** 文字列、文字、テキストブロック、コメントの外にある、1 文字だけの名前 _ を $ にする */
    static String replaceUnderscores(String text) {
        StringBuilder sb = new StringBuilder(text);
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) {
                int end = text.indexOf('\n', i);
                i = end < 0 ? n : end;
            } else if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (text.startsWith("\"\"\"", i)) {
                int end = text.indexOf("\"\"\"", i + 3);
                while (end > 0 && text.charAt(end - 1) == '\\') {
                    end = text.indexOf("\"\"\"", end + 1);
                }
                i = end < 0 ? n : end + 3;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < n && text.charAt(j) != c && text.charAt(j) != '\n') {
                    j += text.charAt(j) == '\\' ? 2 : 1;
                }
                i = j + 1;
            } else {
                if (c == '_' && (i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1)))
                        && (i + 1 >= n || !Character.isJavaIdentifierPart(text.charAt(i + 1)))) {
                    sb.setCharAt(i, '$');
                }
                i++;
            }
        }
        return sb.toString();
    }

    /** ファイルを解析する。解析できなければ警告を出して空を返す。 */
    public Optional<CompilationUnit> parse(Path file) {
        return parsed.computeIfAbsent(file, f -> {
            ParseResult<CompilationUnit> r = parseText(text(f));
            if (r.isSuccessful() && r.getResult().isPresent()) {
                fileOf.put(r.getResult().get(), f);
                return r.getResult();
            }
            String problem = r.getProblems().isEmpty() ? "" : r.getProblems().get(0).getVerboseMessage();
            int nl = problem.indexOf('\n');
            warn.accept(relative(f) + ": Java のソースとして解析できません: " + (nl > 0 ? problem.substring(0, nl) : problem));
            return Optional.empty();
        });
    }

    /**
     * 解析した結果を残さずにファイルを解析する（すでに解析済みなら、その結果を返す）。
     * 呼び出し元を探すときのように、多くのファイルを一度だけ読むときに使い、構文木をメモリに溜めない。
     * 解析できなければ警告を出して空を返す。
     */
    public Optional<CompilationUnit> parseOnce(Path file) {
        Optional<CompilationUnit> cached = parsed.get(file);
        if (cached != null) {
            return cached;
        }
        ParseResult<CompilationUnit> r = parseText(textOnce(file));
        if (r.isSuccessful() && r.getResult().isPresent()) {
            return r.getResult();
        }
        String problem = r.getProblems().isEmpty() ? "" : r.getProblems().get(0).getVerboseMessage();
        int nl = problem.indexOf('\n');
        warn.accept(relative(file) + ": Java のソースとして解析できません: " + (nl > 0 ? problem.substring(0, nl) : problem));
        parsed.put(file, Optional.empty());
        return Optional.empty();
    }

    /**
     * パッケージのフォルダに、その単純名のファイルがあるか。ファイルの場所だけで決め、ファイルは読まない。
     * パッケージの無いファイルでは、読み込んだフォルダの直下のファイルだけを見る
     */
    public boolean hasTypeFile(String pkg, String simpleName) {
        String dir = pkg.replace('.', '/');
        for (Path f : bySimpleName.getOrDefault(simpleName, List.of())) {
            Path parent = f.getParent();
            String rel = parent == null ? "" : root.relativize(parent).toString().replace('\\', '/');
            if (pkg.isEmpty() ? rel.isEmpty() : rel.equals(dir) || rel.endsWith("/" + dir)) {
                return true;
            }
        }
        return false;
    }

    /** 単純名でクラスを探す。同じ名前のクラスが複数あるときは、パッケージ名が近いものを優先する。 */
    public Optional<TypeLocation> findType(String simpleName, String preferPackage) {
        List<Path> files = bySimpleName.getOrDefault(simpleName, List.of());
        TypeLocation best = null;
        for (Path f : files) {
            Optional<CompilationUnit> cu = parse(f);
            if (cu.isEmpty()) {
                continue;
            }
            String pkg = cu.get().getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
            for (TypeDeclaration<?> t : cu.get().findAll(TypeDeclaration.class)) {
                if (t.getNameAsString().equals(simpleName)) {
                    TypeLocation loc = new TypeLocation(f, cu.get(), t);
                    if (pkg.equals(preferPackage)) {
                        return Optional.of(loc);
                    }
                    if (best == null) {
                        best = loc;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** 解析済みのファイルの中の型の場所。 */
    public Optional<TypeLocation> locate(CompilationUnit unit, TypeDeclaration<?> type) {
        Path file = fileOf.get(unit);
        return file == null ? Optional.empty() : Optional.of(new TypeLocation(file, unit, type));
    }

    /** クラスと、それを書いたファイル。 */
    public record TypeLocation(Path file, CompilationUnit unit, TypeDeclaration<?> type) {
    }
}
