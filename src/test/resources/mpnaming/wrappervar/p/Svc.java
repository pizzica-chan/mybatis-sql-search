package p;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

public class Svc {
    private ItemMapper itemMapper;

    public void a(String sub) {
        itemMapper.selectList(new QueryWrapper<Item>().inSql("id", sub));
    }
}
