package x.s;

import java.util.function.Supplier;
import x.m.AMapper;

/** メソッドの宣言の外にある mapper の呼び出し */
public class Places {
    private final AMapper a;
    private final Supplier<Integer> lazy = () -> this.a.s1();
    private final int initial;
    static int loaded;

    static {
        loaded = 1;
    }

    public Places(AMapper a) {
        this.a = a;
        this.initial = a.s2();
    }

    void anon() {
        new Thread(new Runnable() {
            @Override public void run() { a.s3(); }
        }).start();
    }

    int sw(int k) {
        return switch (k) { case 1 -> a.s4(); default -> 0; };
    }

    enum Kind {
        X { int go(AMapper m) { return m.s5(); } };
        abstract int go(AMapper m);
    }

    record R(AMapper m) { R { m.s6(); } }

    static class Inner { int f(AMapper m) { return m.s7(); } }

    int local() {
        class Local { int g() { return a.s8(); } }
        return new Local().g();
    }
}
