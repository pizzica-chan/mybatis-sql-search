package e.s;

public class FakeClient implements Client {
    private Core core;

    public String list() {
        core.touch(4);
        return "";
    }
}
