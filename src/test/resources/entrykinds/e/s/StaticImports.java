package e.s;

import static e.s.Core.util;

/** static import したメソッドの呼び出し */
public class StaticImports {
    private Core core;

    public void imported() {
        util(core);
    }
}
