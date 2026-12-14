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
    private static final String DEFAULT_GATEWAY_URL = "http://localhost:8082";

    private final String apiMode;
    private final String apiBaseUrl;
    private final String gatewayBaseUrl;
    private final boolean gatewayEnabled;

    private AppConfig(String apiMode, String apiBaseUrl, String gatewayBaseUrl, boolean gatewayEnabled) {
        this.apiMode = apiMode;
        this.apiBaseUrl = apiBaseUrl;
        this.gatewayBaseUrl = gatewayBaseUrl;
        this.gatewayEnabled = gatewayEnabled;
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
        String gatewayUrl = System.getProperty("gateway.baseUrl",
                props.getProperty("gateway.baseUrl", DEFAULT_GATEWAY_URL));
        boolean gatewayOn = Boolean.parseBoolean(System.getProperty("gateway.enabled",
                props.getProperty("gateway.enabled", "true")));
        return new AppConfig(mode.trim(), baseUrl.trim(), gatewayUrl.trim(), gatewayOn);
    }

    public String getApiMode() {
        return apiMode;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    /** 通知网关地址；空串表示不经过网关，直接轮询预约服务 */
    public String getGatewayBaseUrl() {
        return gatewayBaseUrl;
    }

    public boolean isGatewayEnabled() {
        return gatewayEnabled && !gatewayBaseUrl.isBlank();
    }

    public boolean isRestMode() {
        return "rest".equalsIgnoreCase(apiMode);
    }
}
