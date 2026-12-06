package com.example.app.diamond;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 影響範囲の木で、くり返し（互いに呼び合うメソッド）と、2 つの経路から同じメソッドに来る形を作る */
@RestController
public class DiamondService {

    private DiamondMapper diamondMapper;

    int count() {
        return diamondMapper.countTags();
    }

    int ping(int n) {
        return n > 0 ? pong(n - 1) : count();
    }

    int pong(int n) {
        return ping(n);
    }

    int left() {
        return count();
    }

    int right() {
        return count();
    }

    int both() {
        return left() + right();
    }

    @GetMapping("/tags/count")
    public int api() {
        return both();
    }
}
