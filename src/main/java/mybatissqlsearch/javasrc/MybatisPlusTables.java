package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * MyBatis-Plus が作る文の、テーブル名の推定。MyBatis-Plus のソース（3.0 のブランチの TableInfoHelper、
 * StringUtils.camelToUnderline、TableName）と同じ規則で、エンティティからテーブル名を作る
 */
public final class MybatisPlusTables {

    /**
     * MyBatis-Plus の BaseMapper が作る文のメソッド。3.0 のブランチの BaseMapper のメソッドに、古いバージョンの selectBatchIds と
     * deleteBatchIds を足した。SqlInjector で足したメソッドは、どのテーブルを使うか分からないので入れない
     */
    static final Set<String> GENERATED_METHODS = Set.of("insert", "insertOrUpdate", "deleteById",
            "deleteByMap", "delete", "deleteByIds", "deleteBatchIds", "updateById", "update", "selectById",
            "selectByIds", "selectBatchIds", "selectByMap", "selectOne", "exists", "selectCount", "selectList",
            "selectMaps", "selectObjs", "selectPage", "selectMapsPage", "selectWithCursor");

    /** テーブル名の作り方を Java のコードで変える、MyBatis-Plus の設定と部品 */
    private static final Pattern NAMING_IN_CODE = Pattern.compile(
            "\\b(?:setTablePrefix|setTableFormat|setTableUnderline)\\s*\\(|DynamicTableName|TableNameHandler");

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

    private MybatisPlusTables() {
    }

    /** ソースがテーブル名の作り方を Java のコードで変えているか（setTablePrefix、DynamicTableNameInnerInterceptor など） */
    static boolean setsNamingInCode(String text) {
        return NAMING_IN_CODE.matcher(text).find() || text.contains("DbConfig") && text.contains("setSchema(");
    }

    /**
     * エンティティのテーブル名を推定する。エンティティの @TableName の値か、無ければクラス名を小文字とアンダースコアにした名前
     * （UserInfo なら user_info）に、table-prefix を付ける（@TableName に名前を書いたときは keepGlobalPrefix = true のときだけ）。
     * schema（@TableName の schema か、application.yml などの schema）があれば、前に「schema.」を付ける。
     * 設定から推定できないとき、エンティティのソースが無いとき、@TableName の値を定数や ${...} で書いたときは null
     *
     * @param entity        エンティティの単純名
     * @param entityPackage エンティティのパッケージ（同じ単純名のクラスが複数あるときに優先する）
     */
    static String table(JavaSources sources, String entity, String entityPackage, TableNaming naming) {
        if (naming.unknown() || entity == null) {
            return null;
        }
        Optional<JavaSources.TypeLocation> loc;
        try {
            loc = sources.findType(entity, entityPackage);
        } catch (RuntimeException | StackOverflowError e) {
            return null;
        }
        if (loc.isEmpty()) {
            return null;
        }
        TypeDeclaration<?> type = loc.get().type();
        String value = null;
        String schema = null;
        boolean keepPrefix = false;
        for (AnnotationExpr a : type.getAnnotations()) {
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
            name = naming.underline() ? camelToUnderline(type.getNameAsString()) : type.getNameAsString();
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
}
