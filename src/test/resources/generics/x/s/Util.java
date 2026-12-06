package x.s;
import x.m.BaseMapper;
public class Util {
    static <M extends BaseMapper<?>> long countOf(M m) { return m.count(); }
}
