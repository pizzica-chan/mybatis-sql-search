package com.example.app.web;

import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;

/** ほかのサービスを呼ぶ Feign のクライアント。マッピングがあっても入口ではない */
@FeignClient("remote")
public interface RemoteClient {

    @GetMapping("/remote/users")
    Map<String, Object> users();
}
