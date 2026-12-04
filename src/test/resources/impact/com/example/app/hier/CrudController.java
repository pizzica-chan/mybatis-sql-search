package com.example.app.hier;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** マッピングを書いた共通のコントローラー。パスの先頭は子クラスの @RequestMapping で決まる */
public abstract class CrudController {

    protected CrudService service;

    @GetMapping("/{id}")
    public Object show(@PathVariable long id) {
        return service.get(id);
    }
}
