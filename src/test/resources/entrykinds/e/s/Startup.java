package e.s;

import javax.annotation.PostConstruct;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

public class Startup {
    @Component
    static class Cli implements CommandLineRunner {
        private Core core;

        @Override
        public void run(String... args) {
            core.touch(5);
        }
    }

    @Component
    static class App implements ApplicationRunner {
        private Core core;

        @Override
        public void run(ApplicationArguments args) {
            core.touch(6);
        }
    }

    @Component
    static class Warm {
        private Core core;

        @PostConstruct
        public void warm() {
            core.touch(7);
        }
    }

    @Component
    static class Props implements InitializingBean {
        private Core core;

        @Override
        public void afterPropertiesSet() {
            core.touch(8);
        }
    }
}
