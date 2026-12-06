package x.s;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 親クラスで宣言したメソッド（AbstractCrudService.get）を、子クラスの型の変数から呼ぶ */
@RestController
public class ItemController {
    private ItemService itemService;

    @GetMapping("/items")
    public Object get() { return itemService.get(1); }
}
