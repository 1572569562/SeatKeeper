package com.seatkeeper.client.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 客户端配置。优先级：-D 系统属性 > classpath:client.properties > 默认值。
 * 这样四机部署时只需要改启动参数，不用重新打包。
 */
public final class AppConfig {

    private static final String DEFAULT_MODE = "mock";
    private static final String DEFAULT_BASE_URL = "http://localhost:8080";

    private final String apiMode;
    private final String apiBaseUrl;

    private AppConfig(String apiMode, String apiBaseUrl) {
        this.apiMode = apiMode;
        this.apiBaseUrl = apiBaseUrl;
    }

    public static AppConfig load() {
        Properties props = new Properties();
        try (InputStream in = AppConfig.class.getResourceAsStream("/client.properties")) {
            if (in != null) {
                props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
            // 配置文件缺失时回退默认值，不影响启动
        }
        String mode = System.getProperty("api.mode", props.getProperty("api.mode", DEFAULT_MODE));
        String baseUrl = System.getProperty("api.baseUrl", props.getProperty("api.baseUrl", DEFAULT_BASE_URL));
        return new AppConfig(mode.trim(), baseUrl.trim());
    }

    public String getApiMode() {
        return apiMode;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public boolean isRestMode() {
        return "rest".equalsIgnoreCase(apiMode);
    }
}
