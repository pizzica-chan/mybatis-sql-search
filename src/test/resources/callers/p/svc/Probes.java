package p.svc;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import p.mapper.MemberMapper;

public class Probes {
    private MemberMapper memberMapper;
    private static MemberMapper STATIC_MAPPER;

    /** 1 無名クラスの中からフィールドを呼ぶ */
    void anon() {
        Runnable r = new Runnable() {
            @Override
            public void run() {
                memberMapper.search(null);
            }
        };
    }

    /** 2 CompletableFuture のラムダ */
    void async() {
        CompletableFuture.supplyAsync(() -> memberMapper.searchByMap(Map.of()));
    }

    /** 3 static のフィールド */
    void stat() {
        STATIC_MAPPER.insertTags(null);
    }

    /** 4 内側のクラスから外側のフィールド */
    class Inner {
        void f() {
            memberMapper.update(null);
        }
    }

    /** 5 キャスト */
    void cast(Object o) {
        ((MemberMapper) o).insert(null);
    }

    /** 6 List の get */
    void listGet(List<MemberMapper> mappers) {
        mappers.get(0).findById(1);
    }

    /** 7 Consumer のラムダの引数 */
    void consumer() {
        Consumer<MemberMapper> c = mm -> mm.search(null);
    }
}
