package com.seatkeeper.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.UserSession;

import java.io.IOException;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 每次登录独享一个通知流。后台单线程串行处理 HTTP、WS 和游标，界面只负责展示。
 * 首次从预约服务同步未读数和断点，之后优先使用推送，断线期间恢复轮询。
 */
public final class NotificationFeed implements AutoCloseable {
    public record Update(int unread, List<NotificationItem> fresh, boolean initial, String status) {}

    private final ApiClient api;
    private final UserSession session;
    private final String gateway;
    private final Executor ui;
    private final Consumer<Update> onUpdate;
    private final Consumer<Throwable> onError;
    private final NotificationSocket.Connector connector;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(work -> {
        Thread thread = new Thread(work, "seatkeeper-notifications");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    private volatile boolean closed;
    private volatile WebSocket socket;
    private boolean started;
    private boolean initial = true;
    private boolean ready;
    private boolean replaced;
    private boolean upstreamUnavailable;
    private int unread;
    private long cursor;
    private int failures;
    private long lastFrameNanos;
    private long retryAtNanos;

    public NotificationFeed(ApiClient api, UserSession session, String gatewayBaseUrl, Executor uiExecutor,
                            Consumer<Update> onUpdate, Consumer<Throwable> onError) {
        this(api, session, gatewayBaseUrl, uiExecutor, onUpdate, onError,
                gatewayBaseUrl != null && !gatewayBaseUrl.isBlank() && session.userId() > 0
                        && "rest".equals(api.mode()) ? NotificationSocket::open : null);
    }

    NotificationFeed(ApiClient api, UserSession session, String gatewayBaseUrl, Executor uiExecutor,
                     Consumer<Update> onUpdate, Consumer<Throwable> onError, NotificationSocket.Connector connector) {
        this.api = api;
        this.session = session;
        this.gateway = gatewayBaseUrl;
        this.ui = uiExecutor;
        this.onUpdate = onUpdate;
        this.onError = onError;
        this.connector = connector;
    }

    public synchronized void start() {
        if (started || closed) {
            return;
        }
        started = true;
        worker.scheduleWithFixedDelay(this::tick, 0, 2, TimeUnit.SECONDS);
    }

    /** 标记已读后重新核对数量。合并重复刷新，推送与刷新共用同一断点。 */
    public void refresh() {
        if (refreshQueued.compareAndSet(false, true)) {
            enqueue(() -> {
                refreshQueued.set(false);
                if (!initial) {
                    poll(true);
                }
            });
        }
    }

    private void tick() {
        if (closed) {
            return;
        }
        // 处理网线拔出等没有 close 帧的断线。网关默认每 30 秒发送一次心跳。
        if (socket != null && System.nanoTime() - lastFrameNanos > TimeUnit.SECONDS.toNanos(ready ? 65 : 10)) {
            disconnect(socket, 4408);
        }
        if (!ready) {
            // 4409 后只读预约服务，不再通过网关建会话挤掉别的连接。
            poll(initial || replaced);
        }
        if (!closed && !initial && connector != null && socket == null && !replaced
                && (failures == 0 || System.nanoTime() - retryAtNanos >= 0)) {
            connect();
        }
    }

    private void poll(boolean history) {
        try {
            if (initial) {
                cursor = api.notificationCursor(session.token());
            }
            List<NotificationItem> items = history ? api.notificationHistory(session.token())
                    : api.notifications(session.token(), cursor);
            present(items, history);
        } catch (Exception e) {
            report(e);
        }
    }

    private void connect() {
        CompletableFuture<WebSocket> opening = null;
        try {
            URI uri = NotificationSocket.endpoint(gateway, session.userId(), cursor);
            opening = connector.open(uri, new NotificationSocket(this));
            WebSocket connected = opening.get(6, TimeUnit.SECONDS);
            synchronized (this) {
                if (closed) {
                    connected.abort();
                    return;
                }
                socket = connected;
            }
            lastFrameNanos = System.nanoTime();
        } catch (Exception failure) {
            if (opening != null) {
                opening.cancel(true);
            }
            if (!closed) {
                backoff();
                showStatus();
            }
        }
    }

    void message(WebSocket source, String text) {
        enqueue(() -> {
            if (source != socket) {
                return;
            }
            try {
                JsonNode frame = NotificationSocket.parse(text);
                lastFrameNanos = System.nanoTime();
                switch (frame.get("type").asText()) {
                    case "ready" -> {
                        ready = true;
                        showStatus();
                    }
                    case "ping" -> {
                        NotificationSocket.send(source, "pong", "ts", frame.path("ts").asLong());
                        failures = 0;
                    }
                    case "notifications" -> {
                        if (!ready) {
                            throw new IOException("网关尚未就绪");
                        }
                        List<NotificationItem> items = NotificationSocket.items(frame);
                        upstreamUnavailable = false;
                        present(items, false);
                        if (!closed && !items.isEmpty()) {
                            NotificationSocket.send(source, "ack", "lastConfirmedId", cursor);
                        }
                        failures = 0;
                    }
                    case "error" -> {
                        if (!"UPSTREAM_UNAVAILABLE".equals(frame.path("code").asText())) {
                            throw new IOException("通知网关协议错误");
                        }
                        upstreamUnavailable = true;
                        showStatus();
                    }
                    default -> { /* 忽略 pong 和将来新增的帧 */ }
                }
                if (!closed) {
                    source.request(1);
                }
            } catch (Exception e) {
                // 无法解析或展示时不能跳过本帧继续推进游标。重连后从上一次成功处补发。
                disconnect(source, 1006);
                report(e);
            }
        });
    }

    private void present(List<NotificationItem> items, boolean history) throws Exception {
        TreeMap<Long, NotificationItem> sorted = new TreeMap<>();
        for (NotificationItem item : items) {
            sorted.put(item.getId(), item);
        }
        long max = sorted.isEmpty() ? 0 : sorted.lastKey();
        // reset-demo 会重新分配 id，仅以完整历史判定旧断点超前。
        boolean reset = history && cursor > max;
        long previous = reset ? 0 : cursor;
        List<NotificationItem> fresh = List.copyOf(sorted.tailMap(previous, false).values());
        int count = history ? 0 : unread;
        for (NotificationItem item : history ? sorted.values() : fresh) {
            if (!item.isRead()) {
                count++;
            }
        }
        display(new Update(count, fresh, initial, status()));
        if (closed) {
            return;
        }
        if (reset) {
            api.resetNotificationCursor(session.token());
        }
        if (max > previous) {
            api.confirmNotificationCursor(session.token(), max);
        }
        cursor = Math.max(previous, max);
        unread = count;
        initial = false;
        if (reset && socket != null) {
            // 仅清理本地游标无法回退网关的活动游标，需用新断点重新握手。
            disconnect(socket, WebSocket.NORMAL_CLOSURE);
        }
    }

    private void display(Update update) throws Exception {
        FutureTask<Void> shown = new FutureTask<>(() -> {
            if (!closed) {
                onUpdate.accept(update);
            }
            return null;
        });
        ui.execute(shown);
        // 只等待后台通知线程。JavaFX 回调成功返回之后才允许确认断点。
        shown.get();
    }

    private String status() {
        if (replaced) {
            return "其他设备已连接，通知改用轮询";
        }
        if (upstreamUnavailable) {
            return "通知服务暂不可用";
        }
        if (ready) {
            return "通知实时推送";
        }
        return failures > 0 ? "通知重连中，暂用轮询" : "通知轮询";
    }

    private void showStatus() {
        try {
            display(new Update(unread, List.of(), false, status()));
        } catch (Exception e) {
            report(e);
        }
    }

    void disconnected(WebSocket source, int code) {
        enqueue(() -> disconnect(source, code));
    }

    private void disconnect(WebSocket source, int code) {
        if (source != socket || closed) {
            return;
        }
        socket = null;
        source.abort();
        ready = false;
        upstreamUnavailable = false;
        replaced = code == 4409;
        if (!replaced) {
            backoff();
        }
        showStatus();
    }

    private void backoff() {
        failures = Math.min(failures + 1, 5);
        retryAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.min(30, 1 << failures));
    }

    private void report(Exception failure) {
        if (!closed) {
            ui.execute(() -> {
                if (!closed) {
                    onError.accept(failure instanceof ExecutionException ? failure.getCause() : failure);
                }
            });
        }
    }

    private void enqueue(Runnable task) {
        try {
            worker.execute(() -> {
                if (!closed) {
                    task.run();
                }
            });
        } catch (RejectedExecutionException e) {
            if (!closed) {
                throw e;
            }
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.shutdownNow();
        WebSocket current = socket;
        if (current != null) {
            current.sendClose(WebSocket.NORMAL_CLOSURE, "").orTimeout(2, TimeUnit.SECONDS)
                    .exceptionally(error -> {
                        current.abort();
                        return null;
                    });
        }
    }
}
