package e.s;

import static e.s.Core.util;

/** 同じ名前のメソッドがクラスにあれば、static import したメソッドは呼ばない（Java と同じ） */
public class Shadowed {
    private Core core;

    public void own() {
        util(core);
    }

    private void util(Core c) {
        c.touch(2);
    }
}
