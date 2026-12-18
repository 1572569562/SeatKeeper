package com.seatkeeper.client.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 断点续拉游标的本地存储：每个学号一个文件，默认在 ~/.seatkeeper/ 下。
 *
 * <p>只做一件事——记住"我已经确认收到哪儿了"。应用崩溃、被关掉、网络断开都不影响它，
 * 下次启动从这个 id 之后继续拉，断线期间的通知由网关/服务端补发（至少一次语义）。</p>
 */
public final class LocalNotificationCursorStore {

    private final Path dir;

    /** 默认位置：~/.seatkeeper/notification-cursor-&lt;学号&gt;.txt */
    public LocalNotificationCursorStore() {
        this(Path.of(System.getProperty("user.home"), ".seatkeeper"));
    }

    /** 可注入目录，单测用临时目录 */
    public LocalNotificationCursorStore(Path dir) {
        this.dir = dir;
    }

    public long load(String studentNo) {
        Path file = fileFor(studentNo);
        if (!Files.isRegularFile(file)) {
            return 0L;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8).trim();
            return text.isEmpty() ? 0L : Math.max(0L, Long.parseLong(text));
        } catch (IOException | NumberFormatException e) {
            return 0L;
        }
    }

    /** 只前移：传入值不大于已存值时不写盘 */
    public void save(String studentNo, long notificationId) {
        if (notificationId <= 0) {
            return;
        }
        long current = load(studentNo);
        if (notificationId <= current) {
            return;
        }
        try {
            Files.createDirectories(dir);
            Path target = fileFor(studentNo);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(tmp, Long.toString(notificationId), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // 游标落盘失败不影响本次会话，最坏情况是重启后多拉一段（幂等）
        }
    }

    /** 服务端数据被重置（通知 id 从头开始）时清空本地游标 */
    public void clear(String studentNo) {
        try {
            java.nio.file.Files.deleteIfExists(fileFor(studentNo));
        } catch (IOException ignored) {
            // 删不掉就下次覆盖，最坏多拉一段
        }
    }

    public Path fileFor(String studentNo) {
        return dir.resolve("notification-cursor-" + sanitize(studentNo) + ".txt");
    }

    private static String sanitize(String studentNo) {
        String value = studentNo == null ? "" : studentNo.trim();
        return value.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
