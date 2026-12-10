package cn.edu.stu.seatkeeper.guardian.client;

/**
 * 内部接口调用失败的分类。
 *
 * <p>分类决定「退避多久」和「要不要继续发第二个接口」：
 * 网络与 5xx 属于暂时性故障，按指数退避；令牌与参数错误属于部署问题，固定节奏重试并告警；
 * 业务失败说明请求本身没错，下一轮自然会重试。
 */
public enum Reason {

    /** 连接被拒绝、DNS 失败等。 */
    CONNECT(true, false),
    /** 连接或读取超时。 */
    TIMEOUT(true, false),
    /** 服务端 5xx 或 429。 */
    HTTP_5XX(true, false),
    /** 401/403：内部令牌不一致。 */
    HTTP_401(false, true),
    /** 其他 4xx：请求体或配置错误。 */
    HTTP_4XX(false, true),
    /** HTTP 200 但响应 code 不是 OK。 */
    BUSINESS(true, false),
    /** 响应不是预期 JSON，或缺少必要字段。 */
    PARSE(true, false);

    private final boolean retryable;
    private final boolean configurationHint;

    Reason(boolean retryable, boolean configurationHint) {
        this.retryable = retryable;
        this.configurationHint = configurationHint;
    }

    /**
     * @return 是否按指数退避（否则固定 5 分钟重试）
     */
    public boolean retryable() {
        return retryable;
    }

    /**
     * @return 是否属于部署配置问题，日志要提示检查环境变量
     */
    public boolean configurationHint() {
        return configurationHint;
    }
}
