package p;

import com.baomidou.mybatisplus.core.config.GlobalConfig;

public class MybatisPlusConfig {
    public GlobalConfig globalConfig() {
        GlobalConfig config = new GlobalConfig();
        GlobalConfig.DbConfig dbConfig = new GlobalConfig.DbConfig();
        dbConfig.setTablePrefix("x_");
        config.setDbConfig(dbConfig);
        return config;
    }
}
