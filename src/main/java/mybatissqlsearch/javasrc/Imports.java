package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * ファイルのパッケージと import。ソースに書いた型の単純名を、Java と同じ優先の順番（名指しの import、同じパッケージ、
 * * の import）でパッケージ付きの名前にする。名指しの import は同じ単純名のほかの型を隠す（JLS 6.4.1）
 *
 * @param pkg          ファイルのパッケージ（無ければ空）
 * @param singles      名指しの import（a.b.UserMapper）
 * @param stars        * の import のパッケージか型（a.b）
 * @param staticSingles 名指しの static import（a.b.Consts.NS）
 * @param staticStars  * の static import の型（a.b.Consts）
 */
public record Imports(String pkg, List<String> singles, List<String> stars, List<String> staticSingles,
                      List<String> staticStars) {

    public static final Imports NONE = new Imports("", List.of(), List.of(), List.of(), List.of());

    public static Imports of(CompilationUnit unit) {
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        List<String> singles = new ArrayList<>();
        List<String> stars = new ArrayList<>();
        List<String> staticSingles = new ArrayList<>();
        List<String> staticStars = new ArrayList<>();
        for (ImportDeclaration imp : unit.getImports()) {
            String name = imp.getNameAsString();
            if (imp.isStatic()) {
                (imp.isAsterisk() ? staticStars : staticSingles).add(name);
            } else {
                (imp.isAsterisk() ? stars : singles).add(name);
            }
        }
        return new Imports(pkg, List.copyOf(singles), List.copyOf(stars), List.copyOf(staticSingles),
                List.copyOf(staticStars));
    }

    /** 名指しの import で単純名 simple を取り込んだ型の名前。無ければ null */
    public String single(String simple) {
        for (String imp : singles) {
            if (imp.endsWith("." + simple)) {
                return imp;
            }
        }
        return null;
    }

    /** 同じパッケージの型としたときの名前 */
    public String samePackage(String simple) {
        return pkg.isEmpty() ? simple : pkg + "." + simple;
    }

    /**
     * 単純名 simple の型の名前を、名指しの import、同じパッケージ、* の import の順に探し、exists が true になる最初の名前を返す。
     * 名指しの import がほかの型（exists が false の型）を指していれば、同じパッケージと * の import は見ずに null を返す
     */
    public String resolve(String simple, Predicate<String> exists) {
        String single = single(simple);
        if (single != null) {
            return exists.test(single) ? single : null;
        }
        String same = samePackage(simple);
        if (exists.test(same)) {
            return same;
        }
        for (String star : stars) {
            if (exists.test(star + "." + simple)) {
                return star + "." + simple;
            }
        }
        return null;
    }

    /**
     * static import で名前 name（フィールドかメソッド）を取り込む型の名前。名指しの static import で取り込んでいれば
     * その型だけを、無ければ * の static import の型をすべて返す
     */
    public List<String> staticTypes(String name) {
        List<String> named = new ArrayList<>();
        for (String imp : staticSingles) {
            if (imp.endsWith("." + name)) {
                named.add(imp.substring(0, imp.length() - name.length() - 1));
            }
        }
        return named.isEmpty() ? staticStars : named;
    }
}
