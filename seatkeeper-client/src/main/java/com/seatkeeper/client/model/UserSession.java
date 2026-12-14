package com.seatkeeper.client.model;

/**
 * 登录会话。credit 由服务端返回，客户端只展示；
 * userId 是通知网关的投递目标（学号不是数字，网关只认主键）。
 */
public record UserSession(String token, long userId, String studentNo, String name, int credit, String role) {
}
