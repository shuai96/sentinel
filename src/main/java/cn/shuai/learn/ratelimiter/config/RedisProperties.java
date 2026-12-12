package cn.shuai.learn.ratelimiter.config;

import cn.shuai.learn.ratelimiter.redis.RedisFallbackStrategy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Redis 限流相关配置。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RedisProperties {

    /**
     * Redis Key 统一前缀。
     */
    @NotBlank
    private String keyPrefix = "app:rate-limit";

    /**
     * Redis 命令超时时间，单位毫秒。
     * <p>
     * 启动时会尝试同步到 Lettuce 客户端；若当前连接工厂不支持，只记录告警，
     * 实际超时以 {@code spring.data.redis.timeout} 为准。
     */
    @NotNull
    @Min(1)
    private Long timeoutMillis = 100L;

    /**
     * Redis 故障时的处理策略。
     */
    @NotNull
    private RedisFallbackStrategy fallbackStrategy = RedisFallbackStrategy.LOCAL_FALLBACK;

    @Valid
    @NotNull
    private SubjectKeyProperties subjectKey = new SubjectKeyProperties();

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix;
    }

    public Long getTimeoutMillis() {
        return timeoutMillis;
    }

    public void setTimeoutMillis(Long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
    }

    public RedisFallbackStrategy getFallbackStrategy() {
        return fallbackStrategy;
    }

    public void setFallbackStrategy(RedisFallbackStrategy fallbackStrategy) {
        this.fallbackStrategy = fallbackStrategy;
    }

    public SubjectKeyProperties getSubjectKey() {
        return subjectKey;
    }

    public void setSubjectKey(SubjectKeyProperties subjectKey) {
        this.subjectKey = subjectKey;
    }
}
