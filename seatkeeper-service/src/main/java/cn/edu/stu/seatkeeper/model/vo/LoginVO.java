package cn.edu.stu.seatkeeper.model.vo;

import java.time.OffsetDateTime;

/**
 * 登录成功响应，字段与 contracts/openapi.yaml 的 LoginVO 一致。
 *
 * @param token JWT
 * @param userId 用户主键（通知网关按它投递，客户端需持久化后上传）
 * @param role 角色
 * @param name 姓名
 * @param credit 当前信用分
 * @param restrictedUntil 信用限制截止时间，可为空
 */
public record LoginVO(String token, long userId, String role, String name, int credit,
                      OffsetDateTime restrictedUntil) { }
