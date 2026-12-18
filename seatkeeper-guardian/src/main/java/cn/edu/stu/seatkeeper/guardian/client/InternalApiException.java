package cn.edu.stu.seatkeeper.guardian.client;

/**
 * 内部接口调用异常。
 *
 * <p>消息里包含可定位的事实（分类、状态码、响应片段），但不包含内部令牌。
 */
public class InternalApiException extends RuntimeException {

    private final Reason reason;
    private final int status;
    private final String detail;

    /**
     * @param reason 失败分类
     * @param status HTTP 状态码，未收到响应时为 0
     * @param detail 已截断的响应片段或底层异常说明
     * @param cause 原始异常，可为空
     */
    public InternalApiException(Reason reason, int status, String detail, Throwable cause) {
        super(buildMessage(reason, status, detail), cause);
        this.reason = reason;
        this.status = status;
        this.detail = detail;
    }

    /**
     * @return 失败分类
     */
    public Reason reason() {
        return reason;
    }

    /**
     * @return HTTP 状态码，未收到响应时为 0
     */
    public int status() {
        return status;
    }

    /**
     * @return 已截断的响应片段
     */
    public String detail() {
        return detail;
    }

    /**
     * @param reason 分类
     * @param status 状态码
     * @param detail 片段
     * @return 面向日志的消息
     */
    private static String buildMessage(Reason reason, int status, String detail) {
        StringBuilder text = new StringBuilder("内部接口调用失败：reason=").append(reason.name());
        if (status > 0) {
            text.append(" status=").append(status);
        }
        if (detail != null && !detail.isBlank()) {
            text.append(" detail=").append(detail);
        }
        return text.toString();
    }
}
