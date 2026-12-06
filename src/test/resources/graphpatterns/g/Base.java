package g;
/** 型引数でサービスを受け取る親クラス */
public class Base<S> {
    protected S service;
    public S getService() { return service; }
}
