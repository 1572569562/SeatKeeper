package cn.edu.stu.seatkeeper.guardian.log;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 事件日志：把 {@code event=... k=v} 统一拼成一行，避免各处手写字符串格式不一致。
 */
public final class EventLog {

    private EventLog() {
    }

    /**
     * @param logger 目标日志
     * @param event 事件名，如 round、backoff
     * @param pairs 交替出现的键与值
     */
    public static void info(Logger logger, String event, Object... pairs) {
        logger.info(build(event, pairs));
    }

    /**
     * @param logger 目标日志
     * @param event 事件名
     * @param pairs 交替出现的键与值
     */
    public static void warn(Logger logger, String event, Object... pairs) {
        logger.warning(build(event, pairs));
    }

    /**
     * @param logger 目标日志
     * @param event 事件名
     * @param error 异常，可为空
     * @param pairs 交替出现的键与值
     */
    public static void error(Logger logger, String event, Throwable error, Object... pairs) {
        logger.log(Level.SEVERE, build(event, pairs), error);
    }

    /**
     * @param event 事件名
     * @param pairs 交替出现的键与值
     * @return 单行消息文本
     */
    static String build(String event, Object... pairs) {
        StringBuilder text = new StringBuilder("event=").append(event);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            text.append(' ').append(pairs[i]).append('=').append(quote(String.valueOf(pairs[i + 1])));
        }
        return text.toString();
    }

    /**
     * @param value 原始值
     * @return 含空格时加引号的值
     */
    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        String flat = value.replace("\r", " ").replace("\n", " ");
        return flat.indexOf(' ') >= 0 ? '"' + flat.replace("\"", "'") + '"' : flat;
    }
}
