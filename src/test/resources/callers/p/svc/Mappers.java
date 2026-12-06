package p.svc;

import p.mapper.MemberMapper;

/** static のメソッドとフィールドで mapper を渡すクラス */
public final class Mappers {
    static MemberMapper MEMBER;

    static MemberMapper member() {
        return MEMBER;
    }
}
