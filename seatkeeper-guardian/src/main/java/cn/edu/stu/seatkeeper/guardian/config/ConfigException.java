package cn.edu.stu.seatkeeper.guardian.config;

/**
 * 配置错误：消息里必须带键名、当前值与期望，方便部署时直接定位。
 */
public class ConfigException extends RuntimeException {

    /**
     * @param message 面向部署人员的说明
     */
    public ConfigException(String message) {
        super(message);
    }

    /**
     * @param message 说明
     * @param cause 原始异常
     */
    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
