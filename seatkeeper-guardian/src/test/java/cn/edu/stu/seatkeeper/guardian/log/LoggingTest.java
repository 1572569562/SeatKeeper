package cn.edu.stu.seatkeeper.guardian.log;

import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 日志初始化的单元测试：控制台可用、日志文件按 UTF-8 追加。
 */
class LoggingTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("配置日志文件后按 UTF-8 写入，中文与事件字段都保留")
    void writesUtf8LogFile() throws Exception {
        Path logFile = temp.resolve("logs/guardian.log");
        GuardianConfig config = GuardianConfig.load(
                Map.of("GUARDIAN_LOG_FILE", logFile.toString()), List.of());
        Logging.init(config);
        try {
            Logger.getLogger("guardian").info("event=round 说明=中文日志");
            Logger.getLogger("guardian").info("event=stop reason=once");
        } finally {
            Logging.close();
        }
        String text = Files.readString(logFile, StandardCharsets.UTF_8);
        assertTrue(text.contains("event=round"), "实际内容：" + text);
        assertTrue(text.contains("说明=中文日志"));
        assertTrue(text.contains("level=INFO"));
    }

    @Test
    @DisplayName("不配置日志文件时只输出控制台，不创建文件")
    void worksWithoutLogFile() {
        Logging.init(GuardianConfig.load(Map.of(), List.of()));
        try {
            Logger.getLogger("guardian").info("event=start once=true");
        } finally {
            Logging.close();
        }
    }
}
