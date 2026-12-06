package p.s;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import p.m.User;
import p.m.UserMapper;

public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {
    public Object a() {
        baseMapper.findActive();
        return baseMapper.selectCount(null);
    }

    public Object b() {
        return getBaseMapper().selectList(null);
    }

    public Object c() {
        return getById(1L);
    }
}
