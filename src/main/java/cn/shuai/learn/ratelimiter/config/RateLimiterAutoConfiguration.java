package cn.shuai.learn.ratelimiter.config;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.monitoring.MicrometerRateLimiterListener;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterListener;
import cn.shuai.learn.ratelimiter.registry.RateLimiterFactory;
import cn.shuai.learn.ratelimiter.registry.RateLimiterRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Map;

/**
 * 限流组件装配入口。
 * <p>
 * 规则 Executor 由 {@link RateLimiterBeanRegistrar} 动态注册为 Bean，Bean 名即规则 ID，
 * 业务通过 {@code @Resource(name = "规则ID")} 注入。
 */
/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
@Configuration(proxyBeanMethods = false)
public class RateLimiterAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterAutoConfiguration.class);

    /**
     * 注册器必须是 BeanFactory 后处理器，才能在业务 Bean 实例化之前完成动态注册。
     * 使用 static 方法避免过早实例化配置类。
     */
    @Bean
    public static RateLimiterBeanRegistrar rateLimiterBeanRegistrar() {
        return new RateLimiterBeanRegistrar();
    }

    @Bean
    public RateLimiterFactory rateLimiterFactory(RateLimiterProperties properties,
                                                 ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                                 ObjectProvider<RateLimiterListener> listenerProvider) {
        return new RateLimiterFactory(properties, redisTemplateProvider, listenerProvider);
    }

    /**
     * 通过注入全部 Executor 建立注册表，保证与 Spring Bean 引用同一个实例。
     */
    @Bean
    public RateLimiterRegistry rateLimiterRegistry(Map<String, RateLimitExecutor> executors) {
        return new RateLimiterRegistry(executors);
    }

    /**
     * 内置 Micrometer 监听器，可通过 monitoring.enabled=false 关闭。
     * 业务自定义 Listener 不受该开关影响。
     */
    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnProperty(
            prefix = RateLimiterBeanRegistrar.CONFIG_PREFIX + ".monitoring",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    public MicrometerRateLimiterListener micrometerRateLimiterListener(MeterRegistry meterRegistry) {
        return new MicrometerRateLimiterListener(meterRegistry);
    }

    /**
     * 把 redis.timeout-millis 同步到 Lettuce 客户端。
     * <p>
     * 该超时作用于应用共享的 Redis 客户端，建议与 spring.data.redis.timeout 保持一致。
     */
    @Bean
    @ConditionalOnProperty(prefix = RateLimiterBeanRegistrar.CONFIG_PREFIX, name = "type", havingValue = "REDIS")
    public LettuceClientConfigurationBuilderCustomizer rateLimiterRedisTimeoutCustomizer(
            RateLimiterProperties properties) {

        long timeoutMillis = properties.getRedis().getTimeoutMillis();
        log.info("Redis 限流命令超时: {} ms", timeoutMillis);

        Duration timeout = Duration.ofMillis(timeoutMillis);
        return builder -> builder.commandTimeout(timeout);
    }
}
