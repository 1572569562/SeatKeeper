package cn.edu.stu.seatkeeper.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 上游调用用的 {@link RestClient.Builder}。
 *
 * <p>超时在这里统一设置（建连 / 读），客户端只负责地址、令牌和解析；
 * 单测可以自己 {@code RestClient.builder()} 后绑定 MockRestServiceServer，不会被这里的超时工厂覆盖。
 */
@Configuration
public class RestClientConfig {

    /**
     * @param properties 网关配置
     * @return 带超时的 builder
     */
    @Bean
    public RestClient.Builder gatewayRestClientBuilder(GatewayProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getService().getConnectTimeoutMs());
        factory.setReadTimeout(properties.getService().getReadTimeoutMs());
        return RestClient.builder().requestFactory(factory);
    }
}
