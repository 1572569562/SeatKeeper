package cn.edu.stu.seatkeeper.gateway.upstream;

/**
 * 通知条目。
 *
 * <p>网关不解析业务语义：{@code type} 保留原始字符串，{@code createdAt} 也按字符串透传，
 * 这样服务端以后新增类型或调整时间格式时网关不用跟着发版（设计 E4、E7）。
 *
 * @param id 通知标识，同时作为投递游标
 * @param type 类型：RESERVATION / CHECKIN / CREDIT / SYSTEM（未知值原样透传）
 * @param content 正文
 * @param readFlag 是否已读
 * @param createdAt 创建时间（ISO-8601 字符串）
 */
public record NotificationItem(long id, String type, String content, boolean readFlag, String createdAt) {
}
