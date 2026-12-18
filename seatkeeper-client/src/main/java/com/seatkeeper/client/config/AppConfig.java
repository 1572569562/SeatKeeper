package com.seatkeeper.client.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** 配置优先级从高到低为启动参数、JVM 属性、用户配置文件和内置配置。 */
public final class AppConfig {
    private static final List<String> KEYS = List.of("api.mode", "api.baseUrl", "gateway.baseUrl", "gateway.enabled");

    private final String apiMode;
    private final String apiBaseUrl;
    private final String gatewayBaseUrl;
    private final boolean gatewayEnabled;

    private AppConfig(Properties values) {
        apiMode = values.getProperty("api.mode", "mock").trim().toLowerCase(Locale.ROOT);
        if (!apiMode.equals("mock") && !apiMode.equals("rest")) {
            throw new IllegalArgumentException("api.mode 只能设置为 mock 或 rest");
        }
        apiBaseUrl = baseUrl("api.baseUrl", values.getProperty("api.baseUrl", "http://localhost:8080"));
        String gateway = values.getProperty("gateway.baseUrl", "http://localhost:8082");
        gatewayBaseUrl = gateway.isBlank() ? "" : baseUrl("gateway.baseUrl", gateway);
        gatewayEnabled = switch (values.getProperty("gateway.enabled", "true").trim().toLowerCase(Locale.ROOT)) {
            case "true" -> !gatewayBaseUrl.isEmpty();
            case "false" -> false;
            default -> throw new IllegalArgumentException("gateway.enabled 只能设置为 true 或 false");
        };
    }

    public static AppConfig load() {
        return load(List.of());
    }

    public static AppConfig load(List<String> args) {
        return load(args, System.getProperties(), Path.of(System.getProperty("user.home"), ".seatkeeper", "client.properties"));
    }

    static AppConfig load(List<String> args, Properties system, Path file) {
        Properties values = new Properties();
        try (InputStream in = AppConfig.class.getResourceAsStream("/client.properties")) {
            if (in != null) {
                values.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            if (!Files.notExists(file)) {
                try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    // Windows 编辑器可能把 UTF-8 BOM 写在第一行的键名前。
                    reader.mark(1);
                    if (reader.read() != '\uFEFF') {
                        reader.reset();
                    }
                    values.load(reader);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("读取学生端配置失败，请检查文件权限和 UTF-8 编码\n" + file, e);
        }
        for (String key : KEYS) {
            String value = system.getProperty(key);
            if (value != null) {
                values.setProperty(key, value);
            }
        }
        for (String arg : args) {
            if (arg.startsWith("--api.") || arg.startsWith("--gateway.")) {
                int separator = arg.indexOf('=');
                if (separator < 0 || !KEYS.contains(arg.substring(2, separator))) {
                    throw new IllegalArgumentException("请使用 --配置名=值，支持的配置名有 " + String.join("、", KEYS));
                }
                values.setProperty(arg.substring(2, separator), arg.substring(separator + 1));
            }
        }
        return new AppConfig(values);
    }

    private static String baseUrl(String key, String raw) {
        try {
            URI uri = new URI(raw.trim());
            if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535 && !uri.getRawAuthority().endsWith(":")
                    && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                return uri.toString().replaceFirst("/+$", "");
            }
        } catch (URISyntaxException ignored) {
            // 不回显原始值，避免在错误提示中显示误填的凭据。
        }
        throw new IllegalArgumentException(key + " 需要有效的 HTTP 或 HTTPS 服务地址，请勿包含账号、密码、查询参数或片段");
    }

    public String getApiMode() {
        return apiMode;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public String getGatewayBaseUrl() {
        return gatewayBaseUrl;
    }

    public boolean isGatewayEnabled() {
        return gatewayEnabled;
    }

    public boolean isRestMode() {
        return "rest".equals(apiMode);
    }
}
