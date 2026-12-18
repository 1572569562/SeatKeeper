package cn.edu.stu.seatkeeper.guardian.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 事件日志拼接的单元测试。
 */
class EventLogTest {

    @Test
    @DisplayName("按 key=value 拼接，事件名固定在首位")
    void buildsKeyValueLine() {
        assertEquals("event=round round=12 processed=3",
                EventLog.build("round", "round", 12, "processed", 3));
    }

    @Test
    @DisplayName("含空格的值加引号，保证一行日志可被按空格切分")
    void quotesValuesWithSpaces() {
        assertEquals("event=backoff reason=\"connection refused\"",
                EventLog.build("backoff", "reason", "connection refused"));
    }

    @Test
    @DisplayName("null 值写成 null，不抛异常")
    void handlesNull() {
        assertTrue(EventLog.build("round", "error", null).endsWith("error=null"));
    }

    @Test
    @DisplayName("键值不成对时忽略最后一个键")
    void ignoresDanglingKey() {
        assertEquals("event=round a=1", EventLog.build("round", "a", 1, "dangling"));
    }
}
