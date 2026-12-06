package p;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import java.nio.file.Files;
import java.nio.file.Path;

public class Svc {
    private UserMapper userMapper;
    private ItemMapper itemMapper;
    private OrderMapper orderMapper;

    public void a(Path path) {
        userMapper.selectById(1L);
        userMapper.findWithOrders();
        itemMapper.selectList(new QueryWrapper<Item>()
                .apply("exists (select 1 from stock s join warehouse w on s.wid = w.id where s.item_id = id)")
                .inSql("id", "select item_id from order_line ol, `orders` o where o.id = ol.order_id")
                .last("limit 10"));
        orderMapper.selectJoinList(Object.class, null);
        // Wrapper ではない exists は見ない
        Files.exists(path);
    }
}
