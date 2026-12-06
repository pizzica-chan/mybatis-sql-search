package x.dao;

public class UserDao extends AbstractDao {
    @Override
    protected String namespace() {
        return "x.m.UserMapper";
    }
}
