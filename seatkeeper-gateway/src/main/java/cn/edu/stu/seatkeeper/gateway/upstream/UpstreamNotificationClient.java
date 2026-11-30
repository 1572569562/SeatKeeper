package cn.edu.stu.seatkeeper.gateway.upstream;

import cn.edu.stu.seatkeeper.gateway.config.GatewayProperties;
import cn.edu.stu.seatkeeper.model.result.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 通过内部接口读取通知的 HTTP 客户端。
 *
 * <p>只调用 {@code GET /api/v1/internal/notifications}，带 {@code X-Internal-Token}；
 * 网关因此不需要数据库账号，也不需要 {@code JWT_SECRET}（设计 §1、D2）。
 *
 * <p>失败语义（设计 E3）：
 * <ul>
 *   <li>401/403 → {@code UPSTREAM_FORBIDDEN}：多半是四机 {@code INTERNAL_TOKEN} 不一致</li>
 *   <li>其他非 2xx、连不上、超时 → {@code UPSTREAM_UNAVAILABLE}</li>
 *   <li>响应缺 {@code data} 或 {@code code != OK} → {@code UPSTREAM_PROTOCOL_ERROR}</li>
 * </ul>
 */
@Component
public class UpstreamNotificationClient implements NotificationSource {

    private static final Logger log = LoggerFactory.getLogger(UpstreamNotificationClient.class);

    private static final String PATH = "/api/v1/internal/notifications";

    private final RestClient restClient;

    /**
     * @param builder Spring Boot 提供的 {@link RestClient.Builder}
     * @param properties 网关配置（地址、令牌、超时）
     * @param objectMapper 复用应用级 ObjectMapper，未知字段宽容解析（设计 E7）
     */
    public UpstreamNotificationClient(RestClient.Builder builder, GatewayProperties properties,
                                      ObjectMapper objectMapper) {
        GatewayProperties.Service service = properties.getService();
        this.restClient = builder
            .baseUrl(service.getBaseUrl())
            .defaultHeader("X-Internal-Token", service.getInternalToken())
            .messageConverters(converters -> replaceJackson(converters, objectMapper))
            .build();
    }

    @Override
    public NotificationPage fetch(long userId, long afterId, int limit) {
        try {
            Result<NotificationPage> body = restClient.get()
                .uri(builder -> builder.path(PATH)
                    .queryParam("userId", userId)
                    .queryParam("afterId", afterId)
                    .queryParam("limit", limit)
                    .build())
                .retrieve()
                .body(new ParameterizedTypeReference<>() { });
            if (body == null) {
                throw new UpstreamException("UPSTREAM_PROTOCOL_ERROR", "内部接口返回空响应");
            }
            if (!"OK".equals(body.code()) || body.data() == null) {
                throw new UpstreamException("UPSTREAM_PROTOCOL_ERROR",
                    "内部接口业务失败：" + body.code() + " " + body.message());
            }
            NotificationPage page = body.data();
            return NotificationPage.of(page.items(), page.lastId(), page.hasMore());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw new UpstreamException("UPSTREAM_FORBIDDEN",
                    "内部令牌被拒绝，检查各机 INTERNAL_TOKEN 是否一致");
            }
            throw new UpstreamException("UPSTREAM_UNAVAILABLE", "内部接口返回 HTTP " + status);
        } catch (ResourceAccessException e) {
            log.warn("upstream_unreachable userId={} message={}", userId, e.getMessage());
            throw new UpstreamException("UPSTREAM_UNAVAILABLE", "连接预约服务失败：" + e.getMessage());
        }
    }

    /**
     * 用应用级 ObjectMapper 替换默认的 Jackson 转换器，保证宽容解析。
     *
     * @param converters 当前转换器列表
     * @param objectMapper 应用级 ObjectMapper
     */
    private static void replaceJackson(java.util.List<HttpMessageConverter<?>> converters,
                                       ObjectMapper objectMapper) {
        converters.removeIf(MappingJackson2HttpMessageConverter.class::isInstance);
        converters.add(0, new MappingJackson2HttpMessageConverter(objectMapper));
    }
}
