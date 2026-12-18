package com.seatkeeper.client.service;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.UserSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NotificationFeedTest {
    private static final UserSession USER = new UserSession("jwt-7", 7, "20239001", "甲", 80, "STUDENT");
    private static final String READY = """
            {"type":"ready","sessionId":"session","afterId":7}
            """;
    private static final String MESSAGE = """
            {"type":"notifications","items":[
              {"id":7,"type":"SYSTEM","content":"已投递","createdAt":"2026-12-14T09:00:00+08:00","readFlag":true},
              {"id":9,"type":"CREDIT","content":"信用变化","createdAt":"2026-12-14T02:00:00Z","readFlag":false}
            ],"lastId":9,"hasMore":false}
            """;
    private final Inbox api = new Inbox();
    private final BlockingQueue<NotificationFeed.Update> updates = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final BlockingQueue<Peer> sockets = new LinkedBlockingQueue<>();
    private NotificationFeed feed;

    @AfterEach
    void tearDown() {
        if (feed != null) {
            feed.close();
        }
    }

    @Test
    void pollsBeforeConnectingAndConfirmsOnlyAfterPresentation() throws Exception {
        api.cursor = 6;
        BlockingQueue<Long> cursorDuringDisplay = new LinkedBlockingQueue<>();
        feed = new NotificationFeed(api, USER, "https://gateway:8082/", Runnable::run, update -> {
            if (!update.fresh().isEmpty()) {
                cursorDuringDisplay.add(api.cursor);
            }
            updates.add(update);
        }, errors::add, this::open);
        feed.start();
        var initial = take(updates);
        assertTrue(initial.initial());
        assertEquals(1, initial.fresh().size());
        assertEquals(6L, take(cursorDuringDisplay));
        Peer socket = take(sockets);
        assertEquals("wss", socket.uri.getScheme());
        assertEquals("/ws/notifications", socket.uri.getPath());
        assertTrue(socket.uri.getQuery().matches("userId=7&clientId=javafx-ws-[0-9a-f-]+&afterId=7"));
        socket.receive(READY);
        assertTrue(take(updates).status().contains("推送"));
        socket.receive("{\"type\":\"ping\",\"ts\":12345}");
        assertEquals("{\"type\":\"pong\",\"ts\":12345}", take(socket.writes));

        socket.listener.onText(socket, MESSAGE.substring(0, 20), false);
        socket.receive(MESSAGE.substring(20));
        var update = take(updates);
        assertEquals(1, update.unread());
        assertEquals(List.of(9L), update.fresh().stream().map(NotificationItem::getId).toList());
        assertEquals(10, update.fresh().get(0).getCreatedAt().getHour());
        assertEquals(7L, take(cursorDuringDisplay));
        assertEquals("{\"type\":\"ack\",\"lastConfirmedId\":9}", take(socket.writes));
        assertEquals(9L, api.cursor);

        socket.receive(MESSAGE);
        assertTrue(take(updates).fresh().isEmpty());
        assertEquals("{\"type\":\"ack\",\"lastConfirmedId\":9}", take(socket.writes));
        assertTrue(errors.isEmpty());
    }

    @Test
    void rejectedDisplayNeverConfirmsAndRetiredSocketCannotDeliverAgain() throws Exception {
        feed = new NotificationFeed(api, USER, "http://localhost", Runnable::run, update -> {
            if (!update.fresh().isEmpty()) {
                throw new IllegalStateException("展示失败");
            }
        }, errors::add, this::open);
        feed.start();
        Peer socket = take(sockets);
        socket.receive(READY);
        socket.receive(MESSAGE);
        assertEquals("展示失败", take(errors).getMessage());
        assertTrue(socket.aborted);
        assertEquals(7L, api.cursor);
        assertTrue(socket.writes.isEmpty());
    }

    @Test
    void reconnectsUsingLastPolledIdAndIgnoresFramesFromOldSocket() throws Exception {
        Peer old = start();
        api.history = List.of(item(7, true), item(8, false));
        old.listener.onClose(old, 4408, "HEARTBEAT_TIMEOUT");
        assertTrue(take(updates).status().contains("重连"));
        assertEquals(7L, take(api.polls));
        assertEquals(8L, take(updates).fresh().get(0).getId());
        Peer next = take(sockets);
        assertTrue(next.uri.getQuery().endsWith("&afterId=8"));
        assertEquals(old.uri.getQuery().split("&afterId")[0], next.uri.getQuery().split("&afterId")[0]);
        old.receive(MESSAGE);
        next.receive(READY);
        next.receive("{\"type\":\"ping\",\"ts\":123}");
        assertEquals("{\"type\":\"pong\",\"ts\":123}", take(next.writes));
        assertTrue(old.writes.isEmpty());
        assertEquals(8L, api.cursor);
    }

    @Test
    void replacedSessionOnlyPollsServiceAndDoesNotFightForGatewaySlot() throws Exception {
        Peer socket = start();
        api.history = List.of(item(7, true), item(10, false));
        socket.listener.onClose(socket, 4409, "REPLACED_BY_NEW_CONNECTION");
        assertTrue(take(updates).status().contains("其他设备"));
        assertEquals(10L, take(updates).fresh().get(0).getId());
        assertTrue(api.polls.isEmpty());
        assertNull(sockets.poll(250, TimeUnit.MILLISECONDS));
    }

    @Test
    void resetsStaleCursorAndRecountsUnreadAfterMarkingRead() throws Exception {
        api.cursor = 90;
        api.history = List.of(item(1, false));
        feed = new NotificationFeed(api, USER, "", Runnable::run, updates::add, errors::add);
        feed.start();
        assertEquals(1, take(updates).unread());
        api.history = List.of(item(1, true));
        feed.refresh();
        var update = take(updates);
        assertEquals(0, update.unread());
        assertTrue(update.fresh().isEmpty());
        assertEquals(1L, api.cursor);
    }

    @Test
    void closeSuppressesPendingUiAndDoesNotConfirmAnotherUsersNotifications() throws Exception {
        BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
        feed = new NotificationFeed(api, USER, "http://gateway", ui::add, updates::add, errors::add, this::open);
        feed.start();
        take(ui).run();
        Peer socket = take(sockets);
        socket.receive(READY);
        take(ui).run();
        socket.receive(MESSAGE);
        Runnable waitingForUi = take(ui);
        feed.close();
        waitingForUi.run();
        assertTrue(socket.closed);
        assertEquals(7L, api.cursor);
        assertTrue(socket.writes.isEmpty());
        assertTrue(updates.stream().allMatch(update -> update.fresh().isEmpty()));
        assertTrue(errors.isEmpty());
    }

    @Test
    void failedHandshakeFallsBackAndReopensFromThePolledCheckpoint() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        feed = new NotificationFeed(api, USER, "http://gateway", Runnable::run, updates::add, errors::add,
                (uri, listener) -> attempts.getAndIncrement() == 0
                        ? CompletableFuture.failedFuture(new java.net.ConnectException())
                        : open(uri, listener));
        feed.start();
        assertTrue(take(updates).initial());
        assertTrue(take(updates).status().contains("轮询"));
        api.history = List.of(item(8, false));
        assertEquals(7L, take(api.polls));
        assertEquals(8L, take(updates).fresh().get(0).getId());
        assertTrue(take(sockets).uri.getQuery().endsWith("&afterId=8"));
        assertEquals(2, attempts.get());
        assertTrue(errors.isEmpty());
    }

    @Test
    void twoUsersHaveIndependentChannelsAndCheckpoints() throws Exception {
        Peer first = start();
        Inbox secondInbox = new Inbox();
        UserSession secondUser = new UserSession("jwt-8", 8, "20239002", "乙", 80, "STUDENT");
        BlockingQueue<NotificationFeed.Update> otherUpdates = new LinkedBlockingQueue<>();
        try (NotificationFeed other = new NotificationFeed(secondInbox, secondUser, "http://gateway",
                Runnable::run, otherUpdates::add, errors::add, this::open)) {
            other.start();
            assertTrue(take(otherUpdates).initial());
            Peer second = take(sockets);
            assertTrue(second.uri.getQuery().startsWith("userId=8&"));
            second.receive(READY);
            assertTrue(take(otherUpdates).status().contains("推送"));
            first.receive(MESSAGE);
            assertEquals(1, take(updates).fresh().size());
            assertTrue(take(first.writes).contains("ack"));
            assertTrue(second.writes.isEmpty());
            assertTrue(otherUpdates.isEmpty());
            assertEquals(9L, api.cursor);
            assertEquals(7L, secondInbox.cursor);
        }
    }

    @Test
    void malformedBatchCannotAdvanceCursorPastMissingNotifications() throws Exception {
        Peer socket = start();
        socket.receive(MESSAGE.replace("\"lastId\":9", "\"lastId\":13"));
        assertNotNull(take(errors));
        assertTrue(socket.writes.isEmpty());
        assertEquals(7L, api.cursor);
    }

    private Peer start() throws Exception {
        feed = new NotificationFeed(api, USER, "http://gateway", Runnable::run, updates::add, errors::add, this::open);
        feed.start();
        assertTrue(take(updates).initial());
        Peer socket = take(sockets);
        socket.receive(READY);
        assertTrue(take(updates).status().contains("推送"));
        return socket;
    }

    private CompletableFuture<WebSocket> open(URI uri, WebSocket.Listener listener) {
        Peer peer = new Peer(uri, listener);
        listener.onOpen(peer);
        sockets.add(peer);
        return CompletableFuture.completedFuture(peer);
    }

    private static <T> T take(BlockingQueue<T> queue) throws InterruptedException {
        T value = queue.poll(6, TimeUnit.SECONDS);
        assertNotNull(value, "未收到预期的通知事件");
        return value;
    }

    private static NotificationItem item(long id, boolean read) {
        return new NotificationItem(id, "SYSTEM", "通知", LocalDateTime.of(2026, 12, 14, 9, 0), read);
    }

    private static final class Inbox extends MockApiClient {
        volatile long cursor = 7;
        volatile List<NotificationItem> history = List.of(item(7, true));
        final BlockingQueue<Long> polls = new LinkedBlockingQueue<>();

        @Override public long notificationCursor(String token) { return cursor; }
        @Override public void resetNotificationCursor(String token) { cursor = 0; }
        @Override public void confirmNotificationCursor(String token, long id) { cursor = Math.max(id, cursor); }
        @Override public List<NotificationItem> notificationHistory(String token) { return history; }

        @Override
        public List<NotificationItem> notifications(String token, long afterId) {
            polls.add(afterId);
            return history.stream().filter(item -> item.getId() > afterId).toList();
        }
    }

    /** 只替换网络传输，使用真实 Listener、解析、调度、断点和 UI 回调。 */
    private static final class Peer implements WebSocket {
        final URI uri;
        final WebSocket.Listener listener;
        final BlockingQueue<String> writes = new LinkedBlockingQueue<>();
        volatile boolean aborted;
        volatile boolean closed;

        Peer(URI uri, WebSocket.Listener listener) {
            this.uri = uri;
            this.listener = listener;
        }

        void receive(String message) {
            listener.onText(this, message, true);
        }

        @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            writes.add(data.toString());
            return CompletableFuture.completedFuture(this);
        }
        @Override public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            closed = true;
            return CompletableFuture.completedFuture(this);
        }
        @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) { throw new AssertionError(); }
        @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer message) { throw new AssertionError(); }
        @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer message) { throw new AssertionError(); }
        @Override public void request(long n) {}
        @Override public String getSubprotocol() { return ""; }
        @Override public boolean isOutputClosed() { return closed; }
        @Override public boolean isInputClosed() { return closed; }
        @Override public void abort() { aborted = true; }
    }
}
