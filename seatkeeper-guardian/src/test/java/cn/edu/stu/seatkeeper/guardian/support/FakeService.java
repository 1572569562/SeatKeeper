package cn.edu.stu.seatkeeper.guardian.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 本地假预约服务：只实现内部批处理接口，用来验证客户端与调度逻辑，不依赖 MySQL。
 *
 * <p>每个响应按入队顺序返回，队列空了就复用最后一个响应，方便写「第一批满、第二批不满」这类场景。
 */
public final class FakeService implements AutoCloseable {

    /** 一次请求的记录。 */
    public record Call(String method, String path, String token, String body) {
    }

    private final HttpServer server;
    private final Deque<Reply> replies = new ArrayDeque<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private volatile int delayMillis;
    private Reply fallback = new Reply(200, "{\"code\":\"OK\",\"data\":{\"processed\":0,\"skipped\":0,\"failed\":0}}");

    /**
     * @param port 端口，0 表示随机空闲端口
     * @throws IOException 端口占用等
     */
    public FakeService(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", this::handle);
        server.setExecutor(null);
        server.start();
    }

    /**
     * @return 实际监听端口
     */
    public int port() {
        return server.getAddress().getPort();
    }

    /**
     * @return 形如 http://127.0.0.1:port 的基础地址
     */
    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    /**
     * @return 收到的请求记录
     */
    public List<Call> calls() {
        return calls;
    }

    /**
     * 设置固定延迟，用于超时测试。
     *
     * @param millis 毫秒
     */
    public void delay(int millis) {
        this.delayMillis = millis;
    }

    /**
     * 依次入队响应。
     *
     * @param status HTTP 状态码
     * @param body 响应体
     * @return 当前实例，便于链式调用
     */
    public FakeService enqueue(int status, String body) {
        replies.add(new Reply(status, body));
        return this;
    }

    /**
     * 设置默认响应（队列空时使用）。
     *
     * @param status HTTP 状态码
     * @param body 响应体
     */
    public void fallback(int status, String body) {
        this.fallback = new Reply(status, body);
    }


    /**
     * @return 收到的 POST 次数
     */
    public int count() {
        return calls.size();
    }

    /**
     * @param suffix 路径后缀，例如 expire-batch
     * @return 命中该路径的请求数
     */
    public long countPath(String suffix) {
        return calls.stream().filter(call -> call.path().endsWith(suffix)).count();
    }

    /**
     * 清空请求记录。
     */
    public void reset() {
        calls.clear();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Call call = new Call(exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("X-Internal-Token"),
                body);
        calls.add(call);
        if (delayMillis > 0) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        Reply reply;
        synchronized (replies) {
            reply = replies.isEmpty() ? fallback : replies.poll();
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(reply.status(), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private record Reply(int status, String body) {
    }
}
