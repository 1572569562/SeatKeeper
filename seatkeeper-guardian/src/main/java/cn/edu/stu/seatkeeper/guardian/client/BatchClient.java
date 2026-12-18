package cn.edu.stu.seatkeeper.guardian.client;

import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 内部批处理接口客户端。
 *
 * <p>只做三件事：带令牌发一次 POST、把响应解析成 {@link BatchResult}、把失败翻译成
 * {@link Reason}。不做重试——重试节奏由调度器统一决定，避免两层重试叠加。
 */
public final class BatchClient {

    /** 响应片段最多保留的字符数，避免把整页 HTML 打进日志。 */
    private static final int BODY_SNIPPET = 200;

    private final GuardianConfig config;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService executor;

    /**
     * @param config 服务地址、令牌与超时
     */
    public BatchClient(GuardianConfig config) {
        this.config = config;
        this.executor = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "guardian-http");
            thread.setDaemon(true);
            return thread;
        });
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(config.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .executor(executor)
                .build();
    }

    /**
     * 调用过期释放批处理。
     *
     * @param limit 本批上限
     * @return 批处理结果
     */
    public BatchResult expire(int limit) {
        return post(GuardianConfig.PATH_EXPIRE, limit);
    }

    /**
     * 调用正常完成批处理。
     *
     * @param limit 本批上限
     * @return 批处理结果
     */
    public BatchResult complete(int limit) {
        return post(GuardianConfig.PATH_COMPLETE, limit);
    }

    /**
     * @param path 内部接口路径
     * @param limit 本批上限
     * @return 批处理结果
     */
    BatchResult post(String path, int limit) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(config.url(path)))
                .timeout(Duration.ofMillis(config.readTimeoutMs()))
                .header("Content-Type", "application/json")
                .header("X-Internal-Token", config.internalToken())
                .POST(HttpRequest.BodyPublishers.ofString("{\"limit\":" + limit + "}", StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException error) {
            throw new InternalApiException(Reason.TIMEOUT, 0, snippet(error.getMessage()), error);
        } catch (IOException error) {
            throw new InternalApiException(Reason.CONNECT, 0, snippet(error.getMessage()), error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new InternalApiException(Reason.CONNECT, 0, "请求被中断", error);
        }
        return parse(path, response.statusCode(), response.body());
    }

    /**
     * 三层解析：状态码 → 业务码 → 数据字段。
     *
     * @param path 请求路径，仅用于错误信息
     * @param status HTTP 状态码
     * @param body 响应体
     * @return 批处理结果
     */
    BatchResult parse(String path, int status, String body) {
        if (status == 401 || status == 403) {
            throw new InternalApiException(Reason.HTTP_401, status, snippet(body), null);
        }
        if (status >= 500 || status == 429) {
            throw new InternalApiException(Reason.HTTP_5XX, status, snippet(body), null);
        }
        if (status >= 400) {
            throw new InternalApiException(Reason.HTTP_4XX, status, snippet(body), null);
        }
        if (status != 200) {
            throw new InternalApiException(Reason.PARSE, status, "非预期状态码 " + path, null);
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException error) {
            throw new InternalApiException(Reason.PARSE, status, snippet(body), error);
        }
        if (root == null || !"OK".equals(root.path("code").asText())) {
            String message = root == null ? "" : root.path("message").asText("");
            throw new InternalApiException(Reason.BUSINESS, status, snippet(message.isBlank() ? body : message), null);
        }
        JsonNode data = root.path("data");
        if (!data.has("processed") || !data.has("skipped") || !data.has("failed")) {
            throw new InternalApiException(Reason.PARSE, status, "响应缺少 processed/skipped/failed", null);
        }
        return new BatchResult(data.get("processed").asInt(), data.get("skipped").asInt(), data.get("failed").asInt());
    }

    /**
     * 释放 HTTP 客户端线程池。
     */
    public void close() {
        executor.shutdownNow();
    }

    /**
     * @param text 原始文本
     * @return 压成单行并截断的片段
     */
    static String snippet(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\r", " ").replace("\n", " ").trim();
        return flat.length() <= BODY_SNIPPET ? flat : flat.substring(0, BODY_SNIPPET) + "…";
    }
}
