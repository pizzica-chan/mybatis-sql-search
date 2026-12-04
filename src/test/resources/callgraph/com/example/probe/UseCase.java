package com.example.probe;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import org.springframework.core.annotation.AliasFor;
import org.springframework.stereotype.Service;

/** 自分で作ったステレオタイプのアノテーション */
@Retention(RetentionPolicy.RUNTIME)
@Service
public @interface UseCase {

    @AliasFor(annotation = Service.class)
    String value() default "";
}
