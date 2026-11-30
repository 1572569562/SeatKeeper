package cn.edu.stu.seatkeeper.gateway.web;

import org.springframework.http.HttpStatus;

/**
 * 网关对外错误。
 *
 * <p>错误码分层（设计 E3）：客户端参数错 400、会话不存在 404、会话被踢 410、
 * 上游被拒 502、上游不可用 503。**不允许**把失败降级成空列表。
 */
public class GatewayException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final HttpStatus status;

    /**
     * @param code 稳定错误码
     * @param message 面向调用者的说明
     * @param status HTTP 状态码
     */
    public GatewayException(String code, String message, HttpStatus status) {
        super(message);
        this.code = code;
        this.status = status;
    }

    /** @return 稳定错误码 */
    public String code() {
        return code;
    }

    /** @return HTTP 状态码 */
    public HttpStatus status() {
        return status;
    }
}
