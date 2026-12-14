package cn.edu.stu.seatkeeper.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关配置。
 *
 * <p>对应 {@code application.yml} 的 {@code gateway.*}；全部支持环境变量覆盖，
 * 便于四机联调时在 D 机只改环境变量、不改 jar。
 */
@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    private final Service service = new Service();
    private final Poll poll = new Poll();
    private final Session session = new Session();
    private final Ws ws = new Ws();

    /** @return 上游预约服务配置 */
    public Service getService() {
        return service;
    }

    /** @return 轮询配置 */
    public Poll getPoll() {
        return poll;
    }

    /** @return 会话配置 */
    public Session getSession() {
        return session;
    }

    /** @return WebSocket 配置 */
    public Ws getWs() {
        return ws;
    }

    /**
     * 上游预约服务（A 机）配置。
     *
     * <p>网关不连数据库，通知全部从 {@code GET /api/v1/internal/notifications} 读取，
     * 因此这里只有地址、内部令牌和超时。
     */
    public static class Service {

        /** 预约服务基地址。 */
        private String baseUrl = "http://127.0.0.1:8080";

        /** 内部接口共享密钥，头名 {@code X-Internal-Token}。 */
        private String internalToken = "dev-internal-token-change-me";

        /** 建连超时（毫秒）。 */
        private int connectTimeoutMs = 2000;

        /** 读超时（毫秒）；必须小于轮询周期，避免拖死后续 tick。 */
        private int readTimeoutMs = 3000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }
    }

    /** 轮询参数（设计 §5）。 */
    public static class Poll {

        /** 轮询周期（毫秒），手册 W4 要求 2 秒。 */
        private long intervalMs = 2000;

        /** 首次执行延迟（毫秒），留出上游启动时间。 */
        private long initialDelayMs = 1000;

        /** 每轮拉取条数，服务端上限 100。 */
        private int pageSize = 50;

        /** 单 tick 单用户最多拉几轮，防止饿死其他用户。 */
        private int maxRounds = 5;

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public long getInitialDelayMs() {
            return initialDelayMs;
        }

        public void setInitialDelayMs(long initialDelayMs) {
            this.initialDelayMs = initialDelayMs;
        }

        public int getPageSize() {
            return pageSize;
        }

        public void setPageSize(int pageSize) {
            this.pageSize = pageSize;
        }

        public int getMaxRounds() {
            return maxRounds;
        }

        public void setMaxRounds(int maxRounds) {
            this.maxRounds = maxRounds;
        }
    }

    /** 会话参数（设计 §2、§6）。 */
    public static class Session {

        /** POLL 会话空闲回收时间（秒）。 */
        private long ttlSeconds = 300;

        /** 同用户最多几个会话，超出踢最久未活跃的。 */
        private int maxPerUser = 4;

        /** 单会话收件箱容量；满了停止推进并置 overflow。 */
        private int inboxCapacity = 200;

        /** 被踢会话标识的保留时间（秒），用于给旧客户端回 410。 */
        private long evictedRetentionSeconds = 600;

        public long getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(long ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }

        public int getMaxPerUser() {
            return maxPerUser;
        }

        public void setMaxPerUser(int maxPerUser) {
            this.maxPerUser = maxPerUser;
        }

        public int getInboxCapacity() {
            return inboxCapacity;
        }

        public void setInboxCapacity(int inboxCapacity) {
            this.inboxCapacity = inboxCapacity;
        }

        public long getEvictedRetentionSeconds() {
            return evictedRetentionSeconds;
        }

        public void setEvictedRetentionSeconds(long evictedRetentionSeconds) {
            this.evictedRetentionSeconds = evictedRetentionSeconds;
        }
    }

    /** WebSocket 参数（设计 §6 E5，W6）。 */
    public static class Ws {

        /** 心跳发送间隔（毫秒）。 */
        private long heartbeatMs = 30000;

        /** 多久没收到 pong 判死（毫秒）。 */
        private long deadMs = 90000;

        /** WS 会话空闲回收时间（秒）；断线宽限，重连可复用同一 sessionId。 */
        private long ttlSeconds = 90;

        /** 连续发送失败几次回收会话。 */
        private int maxSendFailures = 3;

        /** 单帧发送超时（毫秒）。 */
        private int sendTimeoutMs = 3000;

        public long getHeartbeatMs() {
            return heartbeatMs;
        }

        public void setHeartbeatMs(long heartbeatMs) {
            this.heartbeatMs = heartbeatMs;
        }

        public long getDeadMs() {
            return deadMs;
        }

        public void setDeadMs(long deadMs) {
            this.deadMs = deadMs;
        }

        public long getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(long ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }

        public int getMaxSendFailures() {
            return maxSendFailures;
        }

        public void setMaxSendFailures(int maxSendFailures) {
            this.maxSendFailures = maxSendFailures;
        }

        public int getSendTimeoutMs() {
            return sendTimeoutMs;
        }

        public void setSendTimeoutMs(int sendTimeoutMs) {
            this.sendTimeoutMs = sendTimeoutMs;
        }
    }
}
