package cn.edu.stu.seatkeeper.gateway.session;

/** 会话传输方式：W4 只有轮询，W6 增加 WebSocket。 */
public enum Transport {
    /** 客户端轮询网关收件箱。 */
    POLL,
    /** 网关主动推送（W6）。 */
    WS
}
