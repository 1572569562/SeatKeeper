package cn.edu.stu.seatkeeper.guardian.log;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Formatter;
import java.util.logging.LogRecord;

/**
 * 单行日志格式：{@code <ISO 时间> level=INFO event=... k=v ...}。
 *
 * <p>固定成一行是为了三件事：用 findstr/ripgrep 能抓、控制台一屏能放下、
 * 出问题时能直接贴进 issue。堆栈只在 DEBUG 级别才展开。
 */
public final class OneLineFormatter extends Formatter {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    @Override
    public String format(LogRecord record) {
        ZonedDateTime time = ZonedDateTime.ofInstant(record.getInstant(), ZoneId.systemDefault());
        StringBuilder line = new StringBuilder(160)
                .append(TIME.format(time))
                .append(" level=").append(record.getLevel().getName())
                .append(' ').append(formatMessage(record));
        if (record.getThrown() != null) {
            Throwable error = record.getThrown();
            line.append(" error_class=").append(error.getClass().getSimpleName());
            if (error.getMessage() != null) {
                line.append(" error_message=").append(quote(error.getMessage()));
            }
        }
        return line.append(System.lineSeparator()).toString();
    }

    /**
     * 值里出现空格或引号时加引号，避免一行日志被拆错字段。
     *
     * @param value 原始值
     * @return 可安全放进单行的值
     */
    private static String quote(String value) {
        String flat = value.replace("\r", " ").replace("\n", " ");
        return flat.indexOf(' ') >= 0 || flat.indexOf('"') >= 0
                ? '"' + flat.replace("\"", "'") + '"'
                : flat;
    }
}
