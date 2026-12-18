package com.seatkeeper.client.service;

import com.seatkeeper.client.model.ApiException;
import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.model.UserSession;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 内存版数据源：服务端还没就绪时，学生端照样能完整走通预约→签到→超时释放→扣分的闭环。
 * 业务规则与执行手册保持一致：
 * - 同一座位同一时段只能有一条生效预约（对应数据库唯一索引）
 * - 每人最多同时 2 条生效预约
 * - 签到截止 = 时段开始 + 15 分钟
 * - 超时未签到扣 10 分，且只扣一次
 */
public class MockApiClient implements ApiClient {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int CHECK_IN_MINUTES = 15;
    private static final int MAX_ACTIVE_RESERVATIONS = 2;
    private static final int PENALTY = -10;
    private static final int REWARD = 1;
    private static final int MIN_CREDIT = 0;
    private static final int MAX_CREDIT = 100;
    private static final int SLOT_MINUTES = 120;

    private final Clock clock;
    private final List<Room> rooms = new ArrayList<>();
    private final List<SeatDef> seatDefs = new ArrayList<>();
    private final Map<String, Account> accounts = new LinkedHashMap<>();
    private final Map<Long, Reservation> reservations = new LinkedHashMap<>();
    private final Map<String, Long> idempotencyKeys = new HashMap<>();
    private final Map<String, List<NotificationItem>> inbox = new HashMap<>();
    private final Map<String, Integer> credits = new HashMap<>();
    private final Map<String, String> sessions = new HashMap<>();

    private long reservationSeq = 8800L;
    private long notificationSeq = 0L;
    private long tokenSeq = 0L;

    private record Account(String studentNo, String name, String password, int credit) {
    }

    private record SeatDef(long id, String seatNo, String roomId, int row, int col, boolean disabled) {
    }

    public MockApiClient() {
        this(Clock.system(ZONE), true);
    }

    /**
     * @param seedDemoData 是否铺演示数据。单元测试传 false，保证断言结果稳定。
     */
    public MockApiClient(Clock clock, boolean seedDemoData) {
        this.clock = Objects.requireNonNull(clock);
        initRooms();
        initSeats();
        initAccounts();
        if (seedDemoData) {
            seedDemoReservations();
        }
    }

    private void initRooms() {
        rooms.add(new Room("R1", "A区 阅览室", "1F", 6, 8, "A"));
        rooms.add(new Room("R2", "B区 自习室", "1F", 5, 8, "B"));
        rooms.add(new Room("R3", "静音自习区", "2F", 6, 8, "C"));
        rooms.add(new Room("R4", "研讨室", "2F", 4, 6, "D"));
        rooms.add(new Room("R5", "考研专区", "3F", 6, 8, "E"));
    }

    private void initSeats() {
        long seq = 0;
        for (Room room : rooms) {
            int index = 0;
            for (int r = 0; r < room.rows(); r++) {
                for (int c = 0; c < room.cols(); c++) {
                    seq++;
                    index++;
                    String seatNo = room.seatPrefix() + "-" + String.format("%03d", index);
                    boolean disabled = (seq * 13) % 41 == 0;
                    seatDefs.add(new SeatDef(seq, seatNo, room.id(), r, c, disabled));
                }
            }
        }
    }

    private void initAccounts() {
        addAccount("20230101", "张同学", "123456", 80);
        addAccount("20230102", "李同学", "123456", 92);
        addAccount("20230103", "王同学", "123456", 65);
    }

    private void addAccount(String studentNo, String name, String password, int credit) {
        accounts.put(studentNo, new Account(studentNo, name, password, credit));
        credits.put(studentNo, credit);
    }

    @Override
    public synchronized String mode() {
        return "mock";
    }

    @Override
    public synchronized UserSession login(String studentNo, String password) {
        Account account = accounts.get(studentNo);
        if (account == null || !account.password().equals(password)) {
            throw new ApiException("UNAUTHORIZED", "学号或密码错误");
        }
        String token = "mock-" + (++tokenSeq) + "-" + studentNo;
        sessions.put(token, studentNo);
        return new UserSession(token, mockUserId(studentNo), studentNo, account.name(), creditOf(studentNo), "STUDENT");
    }

    @Override
    public synchronized void logout(String token) {
        sessions.remove(token);
    }

    @Override
    public synchronized List<Room> listRooms(String token) {
        requireStudent(token);
        return new ArrayList<>(rooms);
    }

    @Override
    public synchronized List<Seat> listSeats(String token, String roomId, LocalDateTime slotStart) {
        requireStudent(token);
        Room room = roomById(roomId);
        LocalDateTime start = normalize(slotStart);
        List<Seat> seats = new ArrayList<>();
        for (SeatDef def : seatDefs) {
            if (!def.roomId().equals(roomId)) {
                continue;
            }
            Seat.Status status = Seat.Status.AVAILABLE;
            if (def.disabled()) {
                status = Seat.Status.DISABLED;
            } else {
                Reservation active = findActiveReservation(def.id(), start);
                if (active != null) {
                    status = active.getStatus() == Reservation.Status.CHECKED_IN
                            ? Seat.Status.IN_USE : Seat.Status.RESERVED;
                }
            }
            seats.add(new Seat(def.id(), def.seatNo(), room.id(), room.name(), room.floor(),
                    def.row(), def.col(), status));
        }
        return seats;
    }

    @Override
    public synchronized Reservation reserve(String token, long seatId, LocalDateTime slotStart, String idempotencyKey) {
        String studentNo = requireStudent(token);
        if (idempotencyKey != null) {
            idempotencyKey = studentNo + "/" + idempotencyKey;
        }
        if (idempotencyKey != null && idempotencyKeys.containsKey(idempotencyKey)) {
            Reservation existing = reservations.get(idempotencyKeys.get(idempotencyKey));
            if (existing != null) {
                if (existing.getSeatId() != seatId || !existing.getSlotStart().equals(normalize(slotStart))) {
                    throw new ApiException("IDEMPOTENCY_CONFLICT", "同一幂等键对应不同预约");
                }
                return existing.copy();
            }
        }
        SeatDef def = seatDefs.stream()
                .filter(d -> d.id() == seatId)
                .findFirst()
                .orElseThrow(() -> new ApiException("SEAT_NOT_FOUND", "座位不存在"));
        if (def.disabled()) {
            throw new ApiException("SEAT_DISABLED", "该座位已停用");
        }
        LocalDateTime start = normalize(slotStart);
        if (findActiveReservation(seatId, start) != null) {
            throw new ApiException("SEAT_TAKEN", "该座位已被预约");
        }
        long activeCount = reservations.values().stream()
                .filter(r -> r.getStudentNo().equals(studentNo) && r.isActive())
                .count();
        if (activeCount >= MAX_ACTIVE_RESERVATIONS) {
            throw new ApiException("LIMIT_EXCEEDED", "最多同时预约 2 个座位");
        }

        Room room = roomById(def.roomId());
        LocalDateTime end = start.plusMinutes(SLOT_MINUTES);
        Reservation reservation = new Reservation(
                ++reservationSeq, seatId, def.seatNo(), room.name(), studentNo,
                start, end, start.plusMinutes(CHECK_IN_MINUTES), now(),
                Reservation.Status.RESERVED);
        reservations.put(reservation.getId(), reservation);
        if (idempotencyKey != null) {
            idempotencyKeys.put(idempotencyKey, reservation.getId());
        }
        notify(studentNo, "RESERVATION", "预约成功：" + def.seatNo() + "（" + room.name() + "）"
                + Slot.HM.format(start) + "-" + Slot.HM.format(end)
                + "，请在 " + Slot.HM.format(reservation.getCheckInDeadline()) + " 前签到");
        return reservation.copy();
    }

    @Override
    public synchronized List<Slot> listSlots(String token, LocalDate date) {
        requireStudent(token);
        return Slot.fixed();
    }

    @Override
    public synchronized Reservation.Status checkIn(String token, long reservationId, String seatCode) {
        String studentNo = requireStudent(token);
        Reservation reservation = ownedReservation(studentNo, reservationId);
        if (reservation.getStatus() != Reservation.Status.RESERVED) {
            throw new ApiException("INVALID_STATE", "已过期或已取消");
        }
        if (now().isAfter(reservation.getCheckInDeadline())) {
            throw new ApiException("CHECKIN_WINDOW", "不在签到时间窗口内");
        }
        if (seatCode == null || !seatCode.trim().equalsIgnoreCase(reservation.getSeatNo())) {
            throw new ApiException("SEAT_CODE_MISMATCH", "座位码与预约座位不一致");
        }
        reservation.setStatus(Reservation.Status.CHECKED_IN);
        notify(studentNo, "CHECKIN", "签到成功：" + reservation.getSeatNo()
                + "，使用至 " + Slot.HM.format(reservation.getSlotEnd()));
        return Reservation.Status.CHECKED_IN;
    }

    @Override
    public synchronized void cancel(String token, long reservationId) {
        String studentNo = requireStudent(token);
        Reservation reservation = ownedReservation(studentNo, reservationId);
        if (reservation.getStatus() == Reservation.Status.CANCELLED) return;
        if (reservation.getStatus() != Reservation.Status.RESERVED) {
            throw new ApiException("INVALID_STATE", "仅待签到预约可取消");
        }
        reservation.setStatus(Reservation.Status.CANCELLED);
        notify(studentNo, "CANCEL", "已取消预约：" + reservation.getSeatNo());
    }

    @Override
    public synchronized List<Reservation> myReservations(String token) {
        String studentNo = requireStudent(token);
        return reservations.values().stream()
                .filter(r -> r.getStudentNo().equals(studentNo))
                .sorted(Comparator.comparing(Reservation::isActive).reversed()
                        .thenComparing(Reservation::getSlotStart, Comparator.reverseOrder()))
                .limit(20)
                .map(Reservation::copy)
                .collect(Collectors.toList());
    }

    @Override
    public synchronized List<NotificationItem> notifications(String token, long afterId) {
        String studentNo = requireStudent(token);
        return inbox.getOrDefault(studentNo, List.of()).stream()
                .filter(n -> n.getId() > afterId)
                .map(NotificationItem::copy)
                .collect(Collectors.toList());
    }

    @Override
    public synchronized void markNotificationsRead(String token) {
        String studentNo = requireStudent(token);
        for (NotificationItem item : inbox.getOrDefault(studentNo, List.of())) {
            item.markRead();
        }
    }

    @Override
    public synchronized UserSession me(String token) {
        String studentNo = requireStudent(token);
        Account account = accounts.get(studentNo);
        return new UserSession(token, mockUserId(studentNo), studentNo, account.name(), creditOf(studentNo), "STUDENT");
    }

    /** mock 用户主键：稳定但不与真实库冲突，界面用不到，只为会话字段完整 */
    private static long mockUserId(String studentNo) {
        return 900000L + Math.abs(studentNo.hashCode() % 100000L);
    }

    @Override
    public synchronized void maintenance() {
        LocalDateTime now = now();
        for (Reservation reservation : reservations.values()) {
            if (reservation.getStatus() == Reservation.Status.RESERVED
                    && now.isAfter(reservation.getCheckInDeadline())) {
                reservation.setStatus(Reservation.Status.EXPIRED);
                adjustCredit(reservation.getStudentNo(), PENALTY);
                notify(reservation.getStudentNo(), "EXPIRED",
                        "预约 " + reservation.getSeatNo() + " 超时未签到，座位已释放，扣除 "
                                + Math.abs(PENALTY) + " 分信用");
            } else if (reservation.getStatus() == Reservation.Status.CHECKED_IN
                    && !now.isBefore(reservation.getSlotEnd())) {
                reservation.setStatus(Reservation.Status.COMPLETED);
                adjustCredit(reservation.getStudentNo(), REWARD);
                notify(reservation.getStudentNo(), "COMPLETED",
                        "预约 " + reservation.getSeatNo() + " 已正常完成，信用 +" + REWARD);
            }
        }
    }

    /** 演示数据：让座位图一打开就有真实分布，不至于全空（今天 + 明天） */
    private void seedDemoReservations() {
        String[] owners = {"20239001", "20239002", "20239003", "20239004", "20239005"};
        LocalDate today = LocalDate.now(clock);
        for (LocalDate date : List.of(today, today.plusDays(1))) {
            LocalDateTime now = now();
            List<Slot> slots = Slot.fixed();
            for (int slotIndex = 0; slotIndex < slots.size(); slotIndex++) {
                LocalDateTime start = LocalDateTime.of(date, slots.get(slotIndex).start());
                LocalDateTime end = start.plusMinutes(SLOT_MINUTES);
                for (SeatDef def : seatDefs) {
                    if (def.disabled() || (def.id() * 31 + slotIndex * 17) % 10 >= 3) {
                        continue;
                    }
                    Reservation.Status status;
                    if (end.isBefore(now)) {
                        status = Reservation.Status.COMPLETED;
                    } else if (!start.isAfter(now)) {
                        status = Reservation.Status.CHECKED_IN;
                    } else {
                        status = Reservation.Status.RESERVED;
                    }
                    String owner = owners[(int) ((def.id() + slotIndex) % owners.length)];
                    Room room = roomById(def.roomId());
                    reservations.put(++reservationSeq, new Reservation(
                            reservationSeq, def.id(), def.seatNo(), room.name(), owner,
                            start, end, start.plusMinutes(CHECK_IN_MINUTES), start.minusHours(1), status));
                }
            }
        }
    }

    private Reservation findActiveReservation(long seatId, LocalDateTime slotStart) {
        for (Reservation reservation : reservations.values()) {
            if (reservation.getSeatId() == seatId
                    && reservation.getSlotStart().equals(slotStart)
                    && reservation.isActive()) {
                return reservation;
            }
        }
        return null;
    }

    private Reservation ownedReservation(String studentNo, long reservationId) {
        Reservation reservation = reservations.get(reservationId);
        if (reservation == null) {
            throw new ApiException("NOT_FOUND", "预约不存在");
        }
        if (!reservation.getStudentNo().equals(studentNo)) {
            throw new ApiException("FORBIDDEN", "不能操作他人的预约");
        }
        return reservation;
    }

    private String requireStudent(String token) {
        String studentNo = sessions.get(token);
        if (studentNo == null) {
            throw new ApiException("UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return studentNo;
    }

    private Room roomById(String roomId) {
        return rooms.stream()
                .filter(r -> r.id().equals(roomId))
                .findFirst()
                .orElseThrow(() -> new ApiException("NOT_FOUND", "房间不存在"));
    }

    private int creditOf(String studentNo) {
        return credits.getOrDefault(studentNo, 80);
    }

    private void adjustCredit(String studentNo, int delta) {
        int value = creditOf(studentNo) + delta;
        credits.put(studentNo, Math.max(MIN_CREDIT, Math.min(MAX_CREDIT, value)));
    }

    private void notify(String studentNo, String type, String content) {
        inbox.computeIfAbsent(studentNo, k -> new ArrayList<>())
                .add(new NotificationItem(++notificationSeq, type, content, now(), false));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private LocalDateTime normalize(LocalDateTime time) {
        return time.withSecond(0).withNano(0);
    }

    /** 调试用：当前时刻各状态座位数，界面上不需要 */
    public synchronized Map<Seat.Status, Long> statusSummary(String token, String roomId, LocalDateTime slotStart) {
        Map<Seat.Status, Long> summary = new EnumMap<>(Seat.Status.class);
        for (Seat seat : listSeats(token, roomId, slotStart)) {
            summary.merge(seat.status(), 1L, Long::sum);
        }
        return summary;
    }
}
