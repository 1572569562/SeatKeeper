package cn.edu.stu.seatkeeper.gateway.upstream;

/**
 * 上游预约服务调用失败。
 *
 * <p>设计 E3：失败必须显式暴露，**禁止包成空列表**——否则游标不推进却看起来正常，
 * 客户端永远收不到那批消息。
 */
public class UpstreamException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 稳定错误码，直接回给客户端。 */
    private final String code;

    /**
     * @param code 稳定错误码（UPSTREAM_FORBIDDEN / UPSTREAM_UNAVAILABLE / UPSTREAM_PROTOCOL_ERROR）
     * @param message 面向调用者的说明
     */
    public UpstreamException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** @return 稳定错误码 */
    public String code() {
        return code;
    }
}
