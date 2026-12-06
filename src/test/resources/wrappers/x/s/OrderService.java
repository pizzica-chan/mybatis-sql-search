package x.s;

public class OrderService {
    private CommonDao dao;
    private static final String NS = "Order.";

    Object a() { return dao.list("Order.list", null); }

    Object b() { return dao.find(NS + "one", 1); }

    int c() { return dao.exec(null, "Order.add"); }

    long d() { return dao.count("Order.cnt"); }

    String e() { return dao.label("Order.list", null); }
}
