package p.svc;

import java.util.function.Function;
import p.mapper.MemberMapper;

/** SqlSession を開いて mapper を渡すテンプレートのメソッド */
public class Template {
    private MemberMapper mapper;

    <T, R> R execute(Class<T> type, Function<T, R> action) {
        return null;
    }

    Object withMember(Function<MemberMapper, Object> action) {
        return action.apply(mapper);
    }

    void a() {
        execute(MemberMapper.class, m -> m.countBy());          // 15 Class<T> の型変数
        withMember(m -> m.updateStatus());                      // 16 関数型の引数
        new Template().execute(MemberMapper.class, m -> m.findDormant());  // 17 ほかのオブジェクトのメソッドに .class
    }
}
