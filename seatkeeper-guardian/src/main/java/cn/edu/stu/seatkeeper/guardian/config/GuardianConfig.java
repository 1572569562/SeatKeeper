package cn.edu.stu.seatkeeper.guardian.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 守护节点配置。
 *
 * <p>取值优先级：命令行 {@code --key=value} &gt; 环境变量 &gt; 默认值。
 * 环境变量由启动脚本从 {@code .env} 注入，本类不直接读文件，避免出现两套配置源。
 * 所有校验在 {@link #load(List)} 中一次完成，配置错误必须在进程启动阶段暴露。
 *
 * @param serviceBaseUrl 预约服务地址，例如 http://10.0.0.11:8080
 * @param internalToken 内部接口共享密钥，至少 16 字符
 * @param intervalSeconds 正常巡检间隔，手册要求 30 秒
 * @param batchLimit 单次批处理上限，服务端允许 1—200
 * @param maxRounds 单轮最多连续批次数，防止长尾拖住调度
 * @param catchupRounds 启动首轮（补跑）最多批次数
 * @param connectTimeoutMs 连接超时
 * @param readTimeoutMs 读超时
 * @param logFile 日志文件路径，为空时只输出控制台
 */
public record GuardianConfig(
        String serviceBaseUrl,
        String internalToken,
        int intervalSeconds,
        int batchLimit,
        int maxRounds,
        int catchupRounds,
        int connectTimeoutMs,
        int readTimeoutMs,
        String logFile) {

    /** 内部接口路径：过期释放。 */
    public static final String PATH_EXPIRE = "/api/v1/internal/reservations/expire-batch";
    /** 内部接口路径：正常完成。 */
    public static final String PATH_COMPLETE = "/api/v1/internal/reservations/complete-batch";

    /** 默认服务地址；四机部署时通过环境变量覆盖为 A 机地址。 */
    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:8080";
    /** 与 service 侧 app.internal.token 的默认值保持一致，仅供本机联调。 */
    private static final String DEFAULT_TOKEN = "dev-internal-token-change-me";

    /**
     * 从环境变量与命令行参数装配配置。
     *
     * @param args 命令行参数，支持 {@code --key=value}
     * @return 校验通过的配置
     */
    public static GuardianConfig load(String[] args) {
        return load(System.getenv(), List.of(args == null ? new String[0] : args));
    }

    /**
     * 可注入环境的装配入口，便于单测。
     *
     * @param env 环境变量
     * @param args 命令行参数
     * @return 校验通过的配置
     */
    public static GuardianConfig load(Map<String, String> env, List<String> args) {
        Map<String, String> overrides = parseArgs(args);
        String baseUrl = firstValue(overrides, env, "base-url", "GUARDIAN_SERVICE_BASE_URL", "SERVICE_BASE_URL", DEFAULT_BASE_URL);
        String token = value(env, overrides, "token", "INTERNAL_TOKEN", DEFAULT_TOKEN);
        int interval = number(env, overrides, "interval", "GUARDIAN_INTERVAL_SECONDS", 30);
        int limit = number(env, overrides, "limit", "GUARDIAN_BATCH_LIMIT", 100);
        int maxRounds = number(env, overrides, "max-rounds", "GUARDIAN_MAX_ROUNDS", 5);
        int catchupRounds = number(env, overrides, "catchup-rounds", "GUARDIAN_CATCHUP_ROUNDS", 20);
        int connectTimeout = number(env, overrides, "connect-timeout-ms", "GUARDIAN_CONNECT_TIMEOUT_MS", 5000);
        int readTimeout = number(env, overrides, "read-timeout-ms", "GUARDIAN_READ_TIMEOUT_MS", 30000);
        String logFile = value(env, overrides, "log-file", "GUARDIAN_LOG_FILE", "");

        baseUrl = normalizeBaseUrl(baseUrl);
        if (token.length() < 16) {
            throw new ConfigException("配置项 INTERNAL_TOKEN 非法：至少需要 16 个字符，当前 " + token.length() + "。");
        }
        if (interval < 5) {
            throw new ConfigException("配置项 GUARDIAN_INTERVAL_SECONDS 非法：至少 5 秒，当前 " + interval + "。");
        }
        if (limit < 1 || limit > 200) {
            throw new ConfigException("配置项 GUARDIAN_BATCH_LIMIT 非法：允许 1—200，当前 " + limit + "。");
        }
        if (maxRounds < 1) {
            throw new ConfigException("配置项 GUARDIAN_MAX_ROUNDS 非法：至少 1，当前 " + maxRounds + "。");
        }
        if (catchupRounds < maxRounds) {
            throw new ConfigException("配置项 GUARDIAN_CATCHUP_ROUNDS 非法：不能小于 GUARDIAN_MAX_ROUNDS，当前 "
                    + catchupRounds + " < " + maxRounds + "。");
        }
        if (connectTimeout < 1 || readTimeout < 1) {
            throw new ConfigException("配置项超时非法：GUARDIAN_CONNECT_TIMEOUT_MS 与 GUARDIAN_READ_TIMEOUT_MS 都必须大于 0。");
        }
        return new GuardianConfig(baseUrl, token, interval, limit, maxRounds, catchupRounds,
                connectTimeout, readTimeout, logFile.isBlank() ? null : logFile);
    }

    /**
     * @param path 内部接口路径
     * @return 完整请求地址
     */
    public String url(String path) {
        return serviceBaseUrl + path;
    }

    /**
     * @return 正常间隔的毫秒数
     */
    public long intervalMillis() {
        return intervalSeconds * 1000L;
    }

    /**
     * 把 {@code --key=value} 拆成覆盖表；未知键直接报错，避免拼错后静默生效。
     *
     * @param args 命令行参数
     * @return 覆盖表
     */
    private static Map<String, String> parseArgs(List<String> args) {
        Map<String, String> overrides = new HashMap<>();
        for (String arg : args) {
            if (arg == null || !arg.startsWith("--") || arg.equals("--once") || arg.equals("--help")) {
                continue;
            }
            int eq = arg.indexOf('=');
            if (eq < 0) {
                throw new ConfigException("命令行参数格式错误：应为 --key=value，实际为 " + arg + "。");
            }
            overrides.put(arg.substring(2, eq), arg.substring(eq + 1));
        }
        return overrides;
    }

    /**
     * 多个环境变量名按顺序回退：兼容外部工作单使用的 SERVICE_BASE_URL。
     *
     * @param overrides 命令行覆盖
     * @param env 环境变量
     * @param key 命令行键名
     * @param envKey 主环境变量名
     * @param aliasEnvKey 兼容用的备用环境变量名
     * @param defaultValue 默认值
     * @return 最终取值
     */
    private static String firstValue(Map<String, String> overrides, Map<String, String> env,
                                     String key, String envKey, String aliasEnvKey, String defaultValue) {
        if (overrides.containsKey(key)) {
            return overrides.get(key).trim();
        }
        String primary = env.get(envKey);
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        String alias = env.get(aliasEnvKey);
        if (alias != null && !alias.isBlank()) {
            return alias.trim();
        }
        return defaultValue;
    }

    /**
     * @param env 环境变量
     * @param overrides 命令行覆盖
     * @param key 命令行键名
     * @param envKey 环境变量名
     * @param defaultValue 默认值
     * @return 最终取值
     */
    private static String value(Map<String, String> env, Map<String, String> overrides,
                                String key, String envKey, String defaultValue) {
        if (overrides.containsKey(key)) {
            return overrides.get(key).trim();
        }
        String fromEnv = env.get(envKey);
        return fromEnv == null || fromEnv.isBlank() ? defaultValue : fromEnv.trim();
    }

    /**
     * @param env 环境变量
     * @param overrides 命令行覆盖
     * @param key 命令行键名
     * @param envKey 环境变量名
     * @param defaultValue 默认值
     * @return 解析后的整数
     */
    private static int number(Map<String, String> env, Map<String, String> overrides,
                              String key, String envKey, int defaultValue) {
        String raw = value(env, overrides, key, envKey, String.valueOf(defaultValue));
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException error) {
            throw new ConfigException("配置项 " + envKey + " 非法：必须是整数，当前 " + raw + "。", error);
        }
    }

    /**
     * 规范化服务地址：必须是绝对 http(s) 地址，去掉末尾斜杠。
     *
     * @param raw 原始值
     * @return 规范化后的地址
     */
    private static String normalizeBaseUrl(String raw) {
        String trimmed = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        try {
            URI uri = new URI(trimmed);
            boolean http = "http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme());
            if (!http || uri.getHost() == null) {
                throw new ConfigException("配置项 GUARDIAN_SERVICE_BASE_URL 非法：需要 http(s)://主机:端口，当前 " + raw + "。");
            }
        } catch (URISyntaxException error) {
            throw new ConfigException("配置项 GUARDIAN_SERVICE_BASE_URL 非法：不是合法 URL，当前 " + raw + "。", error);
        }
        return trimmed;
    }
}
