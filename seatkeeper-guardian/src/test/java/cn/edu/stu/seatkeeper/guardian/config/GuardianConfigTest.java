package cn.edu.stu.seatkeeper.guardian.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 配置装配与校验的单元测试。
 */
class GuardianConfigTest {

    @Test
    @DisplayName("不设任何变量时使用默认值，且服务地址去掉末尾斜杠")
    void defaults() {
        GuardianConfig config = GuardianConfig.load(Map.of(), List.of());
        assertEquals("http://127.0.0.1:8080", config.serviceBaseUrl());
        assertEquals(30, config.intervalSeconds());
        assertEquals(100, config.batchLimit());
        assertEquals(5, config.maxRounds());
        assertEquals(20, config.catchupRounds());
        assertEquals(5000, config.connectTimeoutMs());
        assertEquals(30000, config.readTimeoutMs());
        assertNull(config.logFile());
        assertEquals("http://127.0.0.1:8080/api/v1/internal/reservations/expire-batch",
                config.url(GuardianConfig.PATH_EXPIRE));
    }

    @Test
    @DisplayName("环境变量覆盖默认值")
    void environmentOverrides() {
        GuardianConfig config = GuardianConfig.load(Map.of(
                "GUARDIAN_SERVICE_BASE_URL", "http://10.0.0.11:8080/",
                "INTERNAL_TOKEN", "0123456789abcdef",
                "GUARDIAN_INTERVAL_SECONDS", "15",
                "GUARDIAN_BATCH_LIMIT", "50",
                "GUARDIAN_MAX_ROUNDS", "3",
                "GUARDIAN_CATCHUP_ROUNDS", "12",
                "GUARDIAN_CONNECT_TIMEOUT_MS", "500",
                "GUARDIAN_READ_TIMEOUT_MS", "3000",
                "GUARDIAN_LOG_FILE", "logs/guardian.log"), List.of());
        assertEquals("http://10.0.0.11:8080", config.serviceBaseUrl());
        assertEquals("0123456789abcdef", config.internalToken());
        assertEquals(15, config.intervalSeconds());
        assertEquals(50, config.batchLimit());
        assertEquals(3, config.maxRounds());
        assertEquals(12, config.catchupRounds());
        assertEquals(500, config.connectTimeoutMs());
        assertEquals(3000, config.readTimeoutMs());
        assertEquals("logs/guardian.log", config.logFile());
    }

    @Test
    @DisplayName("兼容外部工作单的 SERVICE_BASE_URL 变量")
    void supportsServiceBaseUrlAlias() {
        GuardianConfig config = GuardianConfig.load(Map.of("SERVICE_BASE_URL", "http://10.0.0.9:8080/"), List.of());
        assertEquals("http://10.0.0.9:8080", config.serviceBaseUrl());
        GuardianConfig preferred = GuardianConfig.load(Map.of(
                "SERVICE_BASE_URL", "http://10.0.0.9:8080",
                "GUARDIAN_SERVICE_BASE_URL", "http://10.0.0.8:8080"), List.of());
        assertEquals("http://10.0.0.8:8080", preferred.serviceBaseUrl());
    }

    @Test
    @DisplayName("命令行参数优先于环境变量")
    void argumentsOverrideEnvironment() {
        GuardianConfig config = GuardianConfig.load(
                Map.of("GUARDIAN_INTERVAL_SECONDS", "60", "INTERNAL_TOKEN", "env-token-0123456"),
                List.of("--interval=10", "--limit=20", "--token=arg-token-0123456"));
        assertEquals(10, config.intervalSeconds());
        assertEquals(20, config.batchLimit());
        assertEquals("arg-token-0123456", config.internalToken());
    }

    @Test
    @DisplayName("Token 少于 16 字符时拒绝启动，并指出键名与长度")
    void rejectsShortToken() {
        ConfigException error = assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("INTERNAL_TOKEN", "short"), List.of()));
        assertTrue(error.getMessage().contains("INTERNAL_TOKEN"));
        assertTrue(error.getMessage().contains("6"));
    }

    @Test
    @DisplayName("批量上限越界时拒绝启动")
    void rejectsLimitOutOfRange() {
        assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_BATCH_LIMIT", "201"), List.of()));
        assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_BATCH_LIMIT", "0"), List.of()));
    }

    @Test
    @DisplayName("间隔小于 5 秒时拒绝启动")
    void rejectsTooSmallInterval() {
        ConfigException error = assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_INTERVAL_SECONDS", "2"), List.of()));
        assertTrue(error.getMessage().contains("GUARDIAN_INTERVAL_SECONDS"));
    }

    @Test
    @DisplayName("服务地址不是 http(s) 绝对地址时拒绝启动")
    void rejectsInvalidBaseUrl() {
        assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_SERVICE_BASE_URL", "10.0.0.11:8080"), List.of()));
        assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_SERVICE_BASE_URL", "ftp://10.0.0.11"), List.of()));
    }

    @Test
    @DisplayName("非整数配置给出明确错误")
    void rejectsNonNumericValue() {
        ConfigException error = assertThrows(ConfigException.class,
                () -> GuardianConfig.load(Map.of("GUARDIAN_BATCH_LIMIT", "abc"), List.of()));
        assertTrue(error.getMessage().contains("GUARDIAN_BATCH_LIMIT"));
        assertTrue(error.getMessage().contains("abc"));
    }

    @Test
    @DisplayName("补跑轮次不能小于常规轮次")
    void rejectsCatchupSmallerThanMaxRounds() {
        assertThrows(ConfigException.class, () -> GuardianConfig.load(Map.of(
                "GUARDIAN_MAX_ROUNDS", "10",
                "GUARDIAN_CATCHUP_ROUNDS", "5"), List.of()));
    }

    @Test
    @DisplayName("命令行参数缺少等号时报错")
    void rejectsMalformedArgument() {
        assertThrows(ConfigException.class, () -> GuardianConfig.load(Map.of(), List.of("--interval")));
    }

    @Test
    @DisplayName("--once 与 --help 不参与配置覆盖")
    void ignoresFlags() {
        GuardianConfig config = GuardianConfig.load(Map.of(), List.of("--once", "--help"));
        assertEquals(30, config.intervalSeconds());
    }
}
