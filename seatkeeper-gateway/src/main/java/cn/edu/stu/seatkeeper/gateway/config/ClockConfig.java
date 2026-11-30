package cn.edu.stu.seatkeeper.gateway.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 时钟配置。
 *
 * <p>会话 TTL、游标时间戳都走注入的 {@link Clock}，单测里可以换成可控时钟，
 * 不必真的 sleep 5 分钟。
 */
@Configuration
public class ClockConfig {

    /** @return 系统默认时区时钟 */
    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
