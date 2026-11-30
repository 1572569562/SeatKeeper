package cn.edu.stu.seatkeeper.gateway.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 内部接口客户端：解析、令牌头、错误映射。 */
class UpstreamNotificationClientTest {

    private static final String URL =
        "http://127.0.0.1:8080/api/v1/internal/notifications?userId=7&afterId=0&limit=50";

    private MockRestServiceServer server;
    private UpstreamNotificationClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        JsonMapper mapper = JsonMapper.builder()
            .findAndAddModules()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
        client = new UpstreamNotificationClient(builder, new GatewayProperties(), mapper);
    }

    @Test
    @DisplayName("正常响应：带内部令牌头，解析 items/lastId/hasMore，未知字段忽略")
    void parsesPage() {
        server.expect(requestTo(URL))
            .andExpect(header("X-Internal-Token", "dev-internal-token-change-me"))
            .andRespond(withSuccess("""
                {"code":"OK","message":"操作成功","data":{
                  "items":[{"id":9,"type":"SYSTEM","content":"hi","readFlag":false,
                            "createdAt":"2026-11-30T08:00:00+08:00","futureField":1}],
                  "lastId":9,"hasMore":false,"extra":true}}
                """, MediaType.APPLICATION_JSON));

        NotificationPage page = client.fetch(7L, 0L, 50);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).id()).isEqualTo(9);
        assertThat(page.items().get(0).content()).isEqualTo("hi");
        assertThat(page.lastId()).isEqualTo(9);
        assertThat(page.hasMore()).isFalse();
        server.verify();
    }

    @Test
    @DisplayName("403：映射为 UPSTREAM_FORBIDDEN（提示令牌不一致）")
    void forbiddenMapsToForbidden() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.fetch(7L, 0L, 50))
            .isInstanceOfSatisfying(UpstreamException.class,
                e -> assertThat(e.code()).isEqualTo("UPSTREAM_FORBIDDEN"));
    }

    @Test
    @DisplayName("500：映射为 UPSTREAM_UNAVAILABLE")
    void serverErrorMapsToUnavailable() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> client.fetch(7L, 0L, 50))
            .isInstanceOfSatisfying(UpstreamException.class,
                e -> assertThat(e.code()).isEqualTo("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    @DisplayName("业务失败或 data 缺失：映射为 UPSTREAM_PROTOCOL_ERROR，绝不返回空列表")
    void protocolErrorWhenDataMissing() {
        server.expect(requestTo(URL)).andRespond(withSuccess(
            "{\"code\":\"OK\",\"message\":\"操作成功\",\"data\":null}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.fetch(7L, 0L, 50))
            .isInstanceOfSatisfying(UpstreamException.class,
                e -> assertThat(e.code()).isEqualTo("UPSTREAM_PROTOCOL_ERROR"));
    }
}
