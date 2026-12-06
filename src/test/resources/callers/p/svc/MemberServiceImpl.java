package p.svc;

import p.mapper.MemberMapper;

/** 12 型引数で mapper を決める親クラスのフィールドと getter */
public class MemberServiceImpl extends ServiceImpl<MemberMapper, Object> {
    void a() {
        baseMapper.search(null);
    }
    void b() {
        getBaseMapper().searchByMap(null);
    }
    void c() {
        this.baseMapper.insert(null);
    }
}
