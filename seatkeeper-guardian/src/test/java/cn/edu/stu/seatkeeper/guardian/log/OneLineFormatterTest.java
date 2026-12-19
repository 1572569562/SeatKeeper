package cn.edu.stu.seatkeeper.guardian.log;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 单行日志格式的单元测试。
 */
class OneLineFormatterTest {

    private final OneLineFormatter formatter = new OneLineFormatter();

    @Test
    @DisplayName("输出以 ISO 时间与 level 开头，并保留事件字段")
    void formatsTimeLevelAndMessage() {
        LogRecord record = new LogRecord(Level.INFO, "event=round round=12 expire_processed=3");
        String line = formatter.format(record);
        assertTrue(line.endsWith(System.lineSeparator()));
        String flat = line.strip();
        assertTrue(flat.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2}) level=INFO event=round .*"),
                "实际输出：" + flat);
        assertTrue(flat.contains("round=12"));
    }

    @Test
    @DisplayName("异常只追加类名与消息，不展开堆栈")
    void appendsErrorFields() {
        LogRecord record = new LogRecord(Level.WARNING, "event=backoff reason=CONNECT");
        record.setThrown(new IllegalStateException("连接被拒绝"));
        String line = formatter.format(record);
        assertTrue(line.contains("error_class=IllegalStateException"));
        assertTrue(line.contains("error_message="));
        assertTrue(line.lines().count() == 1, "异常也必须保持单行");
    }

    @Test
    @DisplayName("消息里的换行被压成一行，不破坏日志结构")
    void flattensMultilineMessage() {
        LogRecord record = new LogRecord(Level.INFO, "event=round");
        record.setThrown(new RuntimeException("第一行\n第二行"));
        String line = formatter.format(record);
        assertTrue(line.lines().count() == 1, "实际输出：" + line);
        assertTrue(line.contains("第一行 第二行"));
    }
}
