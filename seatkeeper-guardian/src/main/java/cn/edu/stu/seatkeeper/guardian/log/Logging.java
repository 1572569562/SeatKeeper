package cn.edu.stu.seatkeeper.guardian.log;

import cn.edu.stu.seatkeeper.guardian.config.ConfigException;
import cn.edu.stu.seatkeeper.guardian.config.GuardianConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.StreamHandler;

/**
 * 日志初始化：控制台一律单行输出；配置了日志文件时追加写入 UTF-8 文件。
 *
 * <p>不引入 logback/slf4j，守护节点是纯 Java 进程，JUL 足够且少一层依赖。
 */
public final class Logging {

    private static FileHandler fileHandler;

    private Logging() {
    }

    /**
     * 初始化根日志器；重复调用会先清掉旧 handler，避免单测里叠加输出。
     *
     * @param config 配置，只用 logFile 一项
     */
    public static void init(GuardianConfig config) {
        Logger root = Logger.getLogger("");
        for (Handler handler : root.getHandlers()) {
            root.removeHandler(handler);
            handler.close();
        }
        root.setLevel(Level.INFO);
        StreamHandler console = new StreamHandler(System.out, new OneLineFormatter()) {
            @Override
            public synchronized void publish(LogRecord record) {
                super.publish(record);
                flush();
            }
        };
        console.setLevel(Level.INFO);
        root.addHandler(console);
        if (config.logFile() != null) {
            try {
                Path file = Path.of(config.logFile()).toAbsolutePath();
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                fileHandler = new FileHandler(file.toString(), true);
                fileHandler.setEncoding("UTF-8");
                fileHandler.setFormatter(new OneLineFormatter());
                fileHandler.setLevel(Level.INFO);
                root.addHandler(fileHandler);
            } catch (IOException error) {
                throw new ConfigException("配置项 GUARDIAN_LOG_FILE 不可写：" + config.logFile() + "。", error);
            }
        }
    }

    /**
     * 关闭文件 handler；进程退出前调用，保证最后几行落盘。
     */
    public static void close() {
        if (fileHandler != null) {
            fileHandler.close();
            fileHandler = null;
        }
    }
}
