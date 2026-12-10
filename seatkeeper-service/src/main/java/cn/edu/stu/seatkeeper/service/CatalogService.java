package cn.edu.stu.seatkeeper.service;

import cn.edu.stu.seatkeeper.model.vo.SeatVO;
import cn.edu.stu.seatkeeper.model.vo.SlotVO;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 目录查询用例：座位与固定时段。 */
public interface CatalogService {

    /**
     * @param room 阅览室，可为空
     * @param floor 楼层，可为空
     * @param slotStart 时段起点，可为空；传入后按该时段计算占用状态
     * @return 座位列表，含停用座位
     */
    List<SeatVO> listSeats(String room, Integer floor, OffsetDateTime slotStart);

    /**
     * @param date 日期，为空时取服务端当天
     * @return 该日全部固定时段，按开始时间正序
     */
    List<SlotVO> listSlots(LocalDate date);
}
