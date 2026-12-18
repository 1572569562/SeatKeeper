package com.seatkeeper.client.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class AppConfigTest {
    @TempDir Path home;

    private AppConfig load(Properties system, String... args) {
        return AppConfig.load(List.of(args), system, home.resolve("client.properties"));
    }

    @Test
    void firstLaunchUsesBundledMockDefaults() {
        AppConfig config = load(new Properties());
        assertFalse(config.isRestMode());
        assertEquals("http://localhost:8080", config.getApiBaseUrl());
        assertEquals("http://localhost:8082", config.getGatewayBaseUrl());
        assertTrue(config.isGatewayEnabled());
    }

    @Test
    void launcherOverridesJvmThenUtf8UserFileThenDefaults() throws IOException {
        Files.writeString(home.resolve("client.properties"),
                "\uFEFFapi.mode=rest\napi.baseUrl=http://old:8080\ngateway.baseUrl=http://node-d:8082/\n");
        Properties system = new Properties();
        system.setProperty("api.baseUrl", "https://node-a/service/");
        system.setProperty("gateway.baseUrl", "https://old-gateway");
        AppConfig config = load(system, "--gateway.baseUrl=https://gateway/path/", "--gateway.enabled=false");
        assertTrue(config.isRestMode());
        assertEquals("https://node-a/service", config.getApiBaseUrl());
        assertEquals("https://gateway/path", config.getGatewayBaseUrl());
        assertFalse(config.isGatewayEnabled());
        assertEquals("http://node-d:8082", load(new Properties()).getGatewayBaseUrl());
        assertFalse(load(system, "--api.mode=mock").isRestMode());
    }

    @Test
    void executableArgumentsSetNetworkAndBlankGatewayDisablesIt() {
        AppConfig config = load(new Properties(), "--api.mode=rest", "--api.baseUrl=http://10.0.0.1:8080",
                "--gateway.enabled=true", "--gateway.baseUrl=");
        assertTrue(config.isRestMode());
        assertEquals("http://10.0.0.1:8080", config.getApiBaseUrl());
        assertFalse(config.isGatewayEnabled());
    }

    @ParameterizedTest
    @ValueSource(strings = {"--api.mode=rset", "--api.baseUrl", "--api.baseURL=http://node-a:8080",
            "--api.baseUrl=http://user:pass@host", "--api.baseUrl=http://host:99999",
            "--api.baseUrl=http://host?bad", "--api.baseUrl=localhost:8080",
            "--gateway.enabled=yes", "--gateway.baseUrl=ftp://node-d"})
    void refusesBrokenConfigurationInsteadOfStartingInWrongMode(String arg) {
        assertThrows(IllegalArgumentException.class, () -> load(new Properties(), arg));
    }
}
