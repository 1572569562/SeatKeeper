package cn.edu.stu.seatkeeper.gateway.session;

/** 会话状态机：新建 → 活跃 → 关闭（设计 §2）。 */
public enum SessionState {
    /** 刚创建、还没被取过通知。 */
    NEW,
    /** 正常服务中。 */
    ACTIVE,
    /** 已回收：TTL 到期、被同用户第 4 个会话踢掉、或客户端主动关闭。 */
    CLOSED
}
