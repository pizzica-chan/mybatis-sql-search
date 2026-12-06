package p;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;

public interface UserMapper extends BaseMapper<User> {
    // XML も注釈も無いメソッド。ライブラリが作る文ではない
    List<User> findWithOrders();
}
