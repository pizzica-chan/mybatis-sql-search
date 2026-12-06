package g;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 呼び出しの木が、いろいろな書き方の呼び出しをたどるかを確かめる */
@RestController
public class Ctl extends Base<Svc> {
    record Deps(Svc svc) { }
    private Deps deps;
    private Holder holder;
    private List<Svc> list;

    @GetMapping("/1") public int e1() { return deps.svc().a1(); }          // record の部品
    @GetMapping("/2") public int e2() { return holder.getSvc().a2(); }     // ほかのクラスの getter
    @GetMapping("/3") public int e3() { return holder.svc.a3(); }          // ほかのオブジェクトのフィールド
    @GetMapping("/4") public int e4() { return Holder.svc().a4(); }        // static メソッド
    @GetMapping("/5") public int e5() { return list.get(0).a5(); }         // List の get
    @GetMapping("/6") public int e6() { Consumer<Svc> c = s -> s.a6(); return 0; }  // Consumer
    @GetMapping("/7") public int e7() { return service.a7(); }             // 型引数の親クラスのフィールド
    @GetMapping("/8") public int e8() { return getService().a8(); }        // 型引数の親クラスの getter
    @GetMapping("/9") public int e9() { return Holder.STATIC_SVC.a1(); }   // ほかのクラスの static の定数
}
