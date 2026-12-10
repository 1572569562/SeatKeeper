package cn.edu.stu.seatkeeper.service.impl;

import cn.edu.stu.seatkeeper.mapper.ReservationMapper;
import cn.edu.stu.seatkeeper.model.enums.ReservationStatus;
import cn.edu.stu.seatkeeper.model.po.SeatOccupancyRow;
import cn.edu.stu.seatkeeper.model.po.SeatPO;
import cn.edu.stu.seatkeeper.model.po.SlotPO;
import cn.edu.stu.seatkeeper.model.vo.SeatVO;
import cn.edu.stu.seatkeeper.model.vo.SlotVO;
import cn.edu.stu.seatkeeper.service.CatalogDataService;
import cn.edu.stu.seatkeeper.service.CatalogService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 目录查询实现：座位列表可附带"某个时段下"的占用状态。
 *
 * <p>{@code status} 的取值是配置与占用的合并结果：
 * 座位被停用返回 {@code DISABLED}；否则按该时段的活动预约返回
 * {@code RESERVED}（已预约未签到）、{@code IN_USE}（已签到）或 {@code AVAILABLE}。
 * 不传时段时只返回配置状态，与旧行为一致。
 */
@Service
public class CatalogServiceImpl implements CatalogService {

    private static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);
    private static final String AVAILABLE = "AVAILABLE";
    private static final String DISABLED = "DISABLED";
    private static final String RESERVED = "RESERVED";
    private static final String IN_USE = "IN_USE";

    private final CatalogDataService catalogDataService;
    private final ReservationMapper reservationMapper;

    /**
     * @param catalogDataService 成员四提供的目录持久化组件
     * @param reservationMapper 时段占用查询
     */
    public CatalogServiceImpl(CatalogDataService catalogDataService, ReservationMapper reservationMapper) {
        this.catalogDataService = catalogDataService;
        this.reservationMapper = reservationMapper;
    }

    @Override
    public List<SeatVO> listSeats(String room, Integer floor, OffsetDateTime slotStart) {
        List<SeatPO> seats = catalogDataService.listSeats(room, floor);
        Map<Long, ReservationStatus> occupancy = occupancyOf(slotStart);
        return seats.stream().map(seat -> toSeat(seat, occupancy)).toList();
    }

    @Override
    public List<SlotVO> listSlots(LocalDate date) {
        LocalDate day = date == null ? LocalDate.now(OFFSET) : date;
        LocalDateTime from = day.atStartOfDay();
        return catalogDataService.listSlots(from, from.plusDays(1)).stream()
            .map(CatalogServiceImpl::toSlot).toList();
    }

    /**
     * 读取该时段仍占用座位的预约；未传时段时返回空表，调用方据此回退到配置状态。
     * @param slotStart 时段起点，可为空
     * @return 座位标识到预约状态的映射
     */
    private Map<Long, ReservationStatus> occupancyOf(OffsetDateTime slotStart) {
        if (slotStart == null) {
            return Map.of();
        }
        LocalDateTime local = slotStart.atZoneSameInstant(OFFSET).toLocalDateTime();
        return reservationMapper.listSeatOccupancy(local).stream()
            .collect(Collectors.toMap(SeatOccupancyRow::seatId, SeatOccupancyRow::status,
                (first, second) -> second));
    }

    /**
     * @param seat 持久化快照
     * @param occupancy 该时段的占用映射
     * @return 对外视图
     */
    private static SeatVO toSeat(SeatPO seat, Map<Long, ReservationStatus> occupancy) {
        String status;
        if (!AVAILABLE.equals(seat.status())) {
            // 停用优先：即使该时段有历史预约，也展示为停用。
            status = DISABLED;
        } else {
            ReservationStatus occupied = occupancy.get(seat.id());
            status = occupied == null ? AVAILABLE
                : occupied == ReservationStatus.CHECKED_IN ? IN_USE : RESERVED;
        }
        return new SeatVO(seat.id(), seat.room(), seat.floor(), seat.seatNo(), status);
    }

    /**
     * @param slot 持久化快照
     * @return 带 +08:00 偏移的对外视图
     */
    private static SlotVO toSlot(SlotPO slot) {
        return new SlotVO(slot.id(), slot.startTime().atOffset(OFFSET), slot.endTime().atOffset(OFFSET));
    }
}
