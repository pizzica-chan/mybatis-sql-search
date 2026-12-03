package mybatissqlsearch.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * if の test の、同時には真にならない組み合わせを見つける。
 *
 * <p>choose を使わずに {@code <if test="sort == 'asc'">} と {@code <if test="sort == 'desc'">} を並べた文では、
 * すべての if を残すと ORDER BY が 2 回続くような、文法に合わない SQL になる。そこで、test を次の形だけ読み、
 * 同じ名前の値によって同時には真にならない if があれば、その名前に値を 1 つずつ当てて、構文解析に使う SQL を作る。
 *
 * <ul>
 *   <li>{@code x == null}、{@code x != null}</li>
 *   <li>{@code x == 'a'}、{@code x != 'a'}（eq、neq、{@code 'a'.toString()}、{@code 'a'.equals(x)}、
 *       {@code x.equals('a')} も）</li>
 *   <li>{@code x}、{@code !x}、{@code x == true}、{@code x == false}</li>
 * </ul>
 *
 * <p>これらを and（&amp;&amp;）でつないだ test も読む。or を含む test と、ほかの形の条件は、どの値でも真として扱う。
 */
final class IfConditions {

    private IfConditions() {
    }

    enum Kind { NULL, NOT_NULL, LITERAL, TRUE, FALSE }

    /** 名前に当てる値。 */
    record Value(Kind kind, String literal) {
        static final Value NULL = new Value(Kind.NULL, null);
        static final Value NOT_NULL = new Value(Kind.NOT_NULL, null);
        static final Value TRUE = new Value(Kind.TRUE, null);
        static final Value FALSE = new Value(Kind.FALSE, null);
    }

    /** test を and で分けた 1 つの条件。value の値なら真になる（negate なら偽になる）。 */
    private record Part(String subject, Value value, boolean negate) {
    }

    private static final String PATH = "[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*";
    private static final String LITERAL = "'[^']*'|\"[^\"]*\"|-?\\d+(?:\\.\\d+)?|null|true|false";
    private static final Pattern COMPARE = Pattern.compile(
            "(" + PATH + ")\\s*(==|!=|\\beq\\b|\\bneq\\b)\\s*(" + LITERAL + ")(?:\\.toString\\(\\))?");
    private static final Pattern COMPARE_REVERSED = Pattern.compile(
            "(" + LITERAL + ")(?:\\.toString\\(\\))?\\s*(==|!=|\\beq\\b|\\bneq\\b)\\s*(" + PATH + ")");
    private static final Pattern EQUALS = Pattern.compile("(" + PATH + ")\\.equals\\(\\s*('[^']*'|\"[^\"]*\")\\s*\\)");
    private static final Pattern EQUALS_REVERSED = Pattern.compile("('[^']*'|\"[^\"]*\")\\.equals\\(\\s*(" + PATH + ")\\s*\\)");
    private static final Pattern BOOLEAN = Pattern.compile("(!|not\\s+)?\\s*(" + PATH + ")");

    /** test を読む。読めない test（or を含むものなど）は空のリスト。 */
    private static List<Part> parse(String test) {
        List<Part> parts = new ArrayList<>();
        if (test == null) {
            return parts;
        }
        String t = test.trim();
        if (t.isEmpty() || t.matches("(?s).*(\\|\\||\\bor\\b).*")) {
            return parts;
        }
        for (String piece : t.split("&&|\\band\\b")) {
            Part p = parsePart(stripParens(piece.trim()));
            if (p != null) {
                parts.add(p);
            }
        }
        return parts;
    }

    private static String stripParens(String s) {
        while (s.startsWith("(") && s.endsWith(")")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static Part parsePart(String s) {
        Matcher m = COMPARE.matcher(s);
        if (m.matches()) {
            return compare(m.group(1), m.group(2), m.group(3));
        }
        m = COMPARE_REVERSED.matcher(s);
        if (m.matches()) {
            return compare(m.group(3), m.group(2), m.group(1));
        }
        m = EQUALS.matcher(s);
        if (m.matches()) {
            return compare(m.group(1), "==", m.group(2));
        }
        m = EQUALS_REVERSED.matcher(s);
        if (m.matches()) {
            return compare(m.group(2), "==", m.group(1));
        }
        m = BOOLEAN.matcher(s);
        if (m.matches() && !isKeyword(m.group(2))) {
            return new Part(m.group(2), Value.TRUE, m.group(1) != null);
        }
        return null;
    }

    private static boolean isKeyword(String s) {
        return s.equals("null") || s.equals("true") || s.equals("false");
    }

    private static Part compare(String subject, String op, String literal) {
        if (isKeyword(subject)) {
            return null;
        }
        boolean negate = op.equals("!=") || op.equals("neq");
        Value value = switch (literal) {
            case "null" -> Value.NULL;
            case "true" -> Value.TRUE;
            case "false" -> Value.FALSE;
            default -> new Value(Kind.LITERAL, unquote(literal));
        };
        return new Part(subject, value, negate);
    }

    private static String unquote(String literal) {
        return literal.startsWith("'") || literal.startsWith("\"") ? literal.substring(1, literal.length() - 1) : literal;
    }

    /** 条件がその値で偽なら false、真なら true、決められなければ null。 */
    private static Boolean evaluate(Part part, Value assigned) {
        Boolean equal = equal(part.value(), assigned);
        if (equal == null) {
            return null;
        }
        return part.negate() != equal;
    }

    /** 条件の値（expected）と当てた値（assigned）が等しいか。決められなければ null。 */
    private static Boolean equal(Value expected, Value assigned) {
        switch (expected.kind()) {
            case NULL:
                return assigned.kind() == Kind.NULL;
            case TRUE:
                // x（真偽値）は、TRUE なら真、FALSE と null なら偽
                return switch (assigned.kind()) {
                    case TRUE -> true;
                    case FALSE, NULL -> false;
                    default -> null;
                };
            case FALSE:
                return switch (assigned.kind()) {
                    case FALSE -> true;
                    case TRUE, NULL -> false;
                    default -> null;
                };
            case LITERAL:
                return switch (assigned.kind()) {
                    case LITERAL -> assigned.literal().equals(expected.literal());
                    case NULL, TRUE, FALSE -> false;
                    default -> null;
                };
            default:
                return null;
        }
    }

    /** 条件を真にする値。 */
    private static Value satisfying(Part part) {
        if (!part.negate()) {
            return part.value();
        }
        return switch (part.value().kind()) {
            case NULL, LITERAL -> Value.NOT_NULL;
            case TRUE -> Value.FALSE;
            case FALSE -> Value.TRUE;
            default -> null;
        };
    }

    /**
     * 同時には真にならない if のある名前と、その名前に当てる値の候補。どの値を当てても偽になる if がなければ空。
     *
     * @param tests 文の中のすべての if の test
     */
    static Map<String, List<Value>> exclusiveSubjects(List<String> tests) {
        Map<String, List<List<Part>>> testsBySubject = new LinkedHashMap<>();
        Map<String, List<Value>> candidates = new LinkedHashMap<>();
        for (String test : tests) {
            List<Part> parts = parse(test);
            for (Part p : parts) {
                testsBySubject.computeIfAbsent(p.subject(), k -> new ArrayList<>()).add(parts);
                Value v = satisfying(p);
                List<Value> list = candidates.computeIfAbsent(p.subject(), k -> new ArrayList<>());
                if (v != null && !list.contains(v)) {
                    list.add(v);
                }
            }
        }
        Map<String, List<Value>> result = new LinkedHashMap<>();
        candidates.forEach((subject, values) -> {
            if (values.size() < 2) {
                return;
            }
            // 1 つの値で、この名前を使うすべての test を真にできるなら、同時に真になりうるので選ばなくてよい
            for (Value v : values) {
                boolean all = true;
                for (List<Part> parts : testsBySubject.get(subject)) {
                    if (!possible(parts, Map.of(subject, v))) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    return;
                }
            }
            result.put(subject, values);
        });
        return result;
    }

    /** 当てた値で、test が偽と決まらなければ true。 */
    static boolean possible(String test, Map<String, Value> assignment) {
        return assignment.isEmpty() || possible(parse(test), assignment);
    }

    private static boolean possible(List<Part> parts, Map<String, Value> assignment) {
        for (Part p : parts) {
            Value v = assignment.get(p.subject());
            if (v != null && Boolean.FALSE.equals(evaluate(p, v))) {
                return false;
            }
        }
        return true;
    }
}
