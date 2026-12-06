package p;

import com.baomidou.mybatisplus.annotation.TableName;

@TableName(value = "users", schema = "app")
public class User {
    private Long id;
}
