package com.seatkeeper.client.model;

/**
 * 接口错误。code 与 contracts/openapi.yaml 保持一致，message 为服务端原始文案，
 * 界面上展示的中文提示由 UiKit.errorText 统一映射。
 */
public class ApiException extends RuntimeException {

    private final String code;

    public ApiException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
