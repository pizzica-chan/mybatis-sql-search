package p.svc;

import p.mapper.MemberMapper;

/** ほかのオブジェクトが持つ mapper を呼ぶ */
public class Others {
    record Deps(MemberMapper mapper) { }

    static class Holder {
        MemberMapper memberMapper;
        MemberMapper getMapper() { return memberMapper; }
    }

    void viaRecord(Deps deps) {
        deps.mapper().searchByMap(null);   // 8 record の部品
    }

    void viaGetter(Holder h) {
        h.getMapper().insertTags(null);    // 9 ほかのクラスの getter
    }

    void viaField(Holder h) {
        h.memberMapper.update(null);       // 10 ほかのオブジェクトのフィールド
    }

    void fq(p.mapper.MemberMapper m) {
        m.findById(2);                     // 11 パッケージ付きの型
    }
}
