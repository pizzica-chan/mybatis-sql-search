package e.s;

import e.m.TMapper;
import org.springframework.stereotype.Service;

@Service
public class Core {
    private final TMapper mapper;

    public Core(TMapper mapper) {
        this.mapper = mapper;
    }

    public void touch(long id) {
        mapper.touch(id);
    }

    public static void util(Core c) {
        c.touch(1);
    }
}
