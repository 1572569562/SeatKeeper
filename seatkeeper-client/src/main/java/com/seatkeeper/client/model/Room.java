package com.seatkeeper.client.model;

/**
 * 房间（座位网格的容器）。rows/cols 由座位布局决定，仅界面渲染用。
 */
public record Room(String id, String name, String floor, int rows, int cols, String seatPrefix) {
}
