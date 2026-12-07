package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 同じ名前と同じ数の引数のオーバーロード（jpetstore-6 の Order.addLineItem(CartItem) と addLineItem(LineItem)）を、
 * 呼び出しの木でどちらも呼ぶものとすることを確かめる
 */
class OverloadCallsTest {

    @TempDir
    static Path dir;
    private static CallGraph graph;

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        write("d/CartItem.java", "package d; public class CartItem { }");
        write("d/LineItem.java", "package d; public class LineItem { public LineItem(CartItem c) { } }");
        write("d/Order.java", """
                package d;
                public class Order {
                    public void addLineItem(CartItem cartItem) {
                        addLineItem(new LineItem(cartItem));
                    }
                    public void addLineItem(LineItem lineItem) { }
                }
                """);
        write("d/Box.java", """
                package d;
                public final class Box {
                    public void put(CartItem cartItem) { put(new LineItem(cartItem)); }
                    public void put(LineItem lineItem) { }
                }
                """);
        write("s/OrderService.java", """
                package s;
                import d.*;
                public class OrderService {
                    public void add(Order order, CartItem item) { order.addLineItem(item); }
                    public void box(Box box, CartItem item) { box.put(item); }
                }
                """);
        LoadResult result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    /** type のクラスで line 行に宣言した methodName の、呼び出し元のメソッドと行 */
    private static List<String> callers(String type, String methodName, int line) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < graph.size(); i++) {
            CallGraph.Method m = graph.method(i);
            if (m.type().equals(type) && m.name().equals(methodName) && m.line() == line) {
                for (CallGraph.CallSite c : graph.callersOf(i)) {
                    out.add(graph.method(c.from()).displayName() + ":" + c.line());
                }
            }
        }
        return out;
    }

    @Test
    void overloadsWithTheSameArgumentCountAreBothCalled() {
        // 直す前は、変数の型のクラスで動くメソッドを探すとき、先に書いたオーバーロードだけを残していた
        assertEquals(List.of("Order.addLineItem:4", "OrderService.add:4"), callers("d.Order", "addLineItem", 6));
        assertEquals(List.of("OrderService.add:4"), callers("d.Order", "addLineItem", 3));
        // 子クラスの無い final のクラスでも同じ
        assertEquals(List.of("Box.put:3", "OrderService.box:5"), callers("d.Box", "put", 4));
    }
}
