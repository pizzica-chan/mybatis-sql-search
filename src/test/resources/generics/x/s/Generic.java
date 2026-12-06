package x.s;
import x.m.BaseMapper;
public class Generic {
    private BaseMapper<?> base;
    long d() { return base.count(); }   // runtime type unknown
}
