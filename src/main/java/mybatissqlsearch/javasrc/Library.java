package mybatissqlsearch.javasrc;

import java.util.Set;

/**
 * 継承するだけで、起動時に文を作るライブラリ。mapper の型のパッケージで見分ける。
 * ライブラリを足すときは、ここに 1 行足す。テーブルを推定するライブラリでは、作る文のメソッドも書く
 */
public enum Library {
    MYBATIS_PLUS("com.baomidou.mybatisplus.", "MyBatis-Plus", "selectById", MybatisPlusTables.GENERATED_METHODS),
    // mybatis-plus-join の MPJBaseMapper は BaseMapper を継承し、ほかのテーブルと結合する文（selectJoinList など）も作る
    MYBATIS_PLUS_JOIN("com.github.yulichang.", "MyBatis-Plus-Join", "selectJoinList", Set.of()),
    MYBATIS_FLEX("com.mybatisflex.", "MyBatis-Flex", "selectOneById", Set.of()),
    TK_MAPPER("tk.mybatis.mapper.", "通用 Mapper（tk.mybatis）", "selectByPrimaryKey", Set.of()),
    IO_MYBATIS_MAPPER("io.mybatis.mapper.", "MyBatis Mapper（io.mybatis）", "selectByPrimaryKey", Set.of()),
    MYBATIS_DYNAMIC_SQL("org.mybatis.dynamic.sql.", "MyBatis Dynamic SQL", "count", Set.of());

    private final String packagePrefix;
    private final String label;
    private final String exampleMethod;
    private final Set<String> generatedMethods;

    Library(String packagePrefix, String label, String exampleMethod, Set<String> generatedMethods) {
        this.packagePrefix = packagePrefix;
        this.label = label;
        this.exampleMethod = exampleMethod;
        this.generatedMethods = generatedMethods;
    }

    /** 画面と警告に出す名前 */
    public String label() {
        return label;
    }

    /** ライブラリが作る文の例（MyBatis-Plus なら selectById） */
    public String exampleMethod() {
        return exampleMethod;
    }

    /**
     * ライブラリが mapper ごとに作る文のメソッドの名前。エンティティからテーブルを推定するライブラリ（MyBatis-Plus）だけが持つ。
     * ほかのメソッドの呼び出しでは、どのテーブルを使うか分からない
     */
    public Set<String> generatedMethods() {
        return generatedMethods;
    }

    /** ライブラリが作る文のテーブルを、エンティティから推定するか */
    public boolean infersTables() {
        return this == MYBATIS_PLUS;
    }

    /** 型の名前（パッケージ付き）から分かるライブラリ。ライブラリの型でなければ null */
    public static Library of(String typeName) {
        for (Library l : values()) {
            if (typeName.startsWith(l.packagePrefix)) {
                return l;
            }
        }
        return null;
    }

    /** ソースの文字列に、どれかのライブラリのパッケージの名前が出てくるか。出てこないファイルは解析しない */
    static boolean mentionedIn(String text) {
        for (Library l : values()) {
            if (text.contains(l.packagePrefix.substring(0, l.packagePrefix.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    /** import の * のパッケージ（com.baomidou.mybatisplus.core.mapper）が、どれかのライブラリのものか */
    static boolean isLibraryPackage(String pkg) {
        return of(pkg + ".") != null;
    }
}
