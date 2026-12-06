package g;
public class Holder {
    Svc svc;
    Svc getSvc() { return svc; }
    static Svc STATIC_SVC;
    static Svc svc() { return STATIC_SVC; }
}
