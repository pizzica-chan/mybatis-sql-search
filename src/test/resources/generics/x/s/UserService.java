package x.s;
import x.m.UserMapper;
public class UserService {
    private UserMapper userMapper;
    Object a() { return userMapper.findById(1); }   // UserMapper.findById
    long b() { return userMapper.count(); }          // UserMapper.count (child first), not BaseMapper.count
}
