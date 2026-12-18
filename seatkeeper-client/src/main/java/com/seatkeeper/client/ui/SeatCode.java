package com.seatkeeper.client.ui;

import java.util.regex.Pattern;

/** 先按预约中的真实座位号校验，允许服务端使用演示数据以外的编号。 */
final class SeatCode {
    private static final Pattern COMMON_FORMAT = Pattern.compile("[A-Za-z]+-?[0-9]+");

    private SeatCode() {
    }

    static String validate(String input, String expected) {
        String code = input == null ? "" : input.strip();
        if (code.isEmpty()) {
            throw new IllegalArgumentException("请输入座位码");
        }
        if (code.length() > 32) {
            throw new IllegalArgumentException("座位码不能超过 32 个字符");
        }
        if (code.equalsIgnoreCase(expected)) {
            return expected;
        }
        if (!COMMON_FORMAT.matcher(code).matches()) {
            throw new IllegalArgumentException("座位码格式有误，请按座位上的标识输入");
        }
        throw new IllegalArgumentException("座位码与预约座位不一致，请核对后重试");
    }
}
