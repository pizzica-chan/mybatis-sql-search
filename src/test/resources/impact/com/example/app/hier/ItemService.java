package com.example.app.hier;

/** get は親クラスから受け継ぎ、インターフェースを実装する。mapper の名前はこのファイルに出てこない */
public class ItemService extends AbstractCrudService implements CrudService {

    public Object first() {
        return repo.findOrders(1L);
    }
}
