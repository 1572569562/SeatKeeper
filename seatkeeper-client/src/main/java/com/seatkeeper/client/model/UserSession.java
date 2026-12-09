package com.seatkeeper.client.model;

/**
 * 登录会话。credit 由服务端返回，客户端只展示。
 */
public record UserSession(String token, String studentNo, String name, int credit, String role) {
}
