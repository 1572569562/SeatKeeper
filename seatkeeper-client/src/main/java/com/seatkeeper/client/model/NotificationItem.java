package com.seatkeeper.client.model;

import java.time.LocalDateTime;

/**
 * 通知。先落库再投递，客户端展示与未读数都基于这里的记录。
 */
public class NotificationItem {

    private final long id;
    private final String type;
    private final String content;
    private final LocalDateTime createdAt;
    private boolean read;

    public NotificationItem(long id, String type, String content, LocalDateTime createdAt, boolean read) {
        this.id = id;
        this.type = type;
        this.content = content;
        this.createdAt = createdAt;
        this.read = read;
    }

    public NotificationItem copy() {
        return new NotificationItem(id, type, content, createdAt, read);
    }

    public long getId() {
        return id;
    }

    public String getType() {
        return type;
    }

    public String getContent() {
        return content;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public boolean isRead() {
        return read;
    }

    public void markRead() {
        this.read = true;
    }
}
