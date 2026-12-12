package cn.shuai.learn.ratelimiter.config;

import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 限流组件根配置。
 * <p>
 * 该对象由 {@link RateLimiterBeanRegistrar} 统一绑定并校验，容器中只会存在
 * 这一份实例，避免注册器和 @ConfigurationProperties 各自绑定一份。
 */
/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
@ConfigurationProperties(prefix = "user-rate-limiter")
public class RateLimiterProperties {

    /**
     * 全局限流实现：LOCAL / REDIS，启动后固定。
     */
    @NotNull
    private RateLimiterType type;

    @Valid
    private RedisProperties redis = new RedisProperties();

    @Valid
    private MonitoringProperties monitoring = new MonitoringProperties();

    /**
     * 业务规则。规则 ID 同时是 Spring Bean 名称。
     */
    @NotEmpty
    private Map<String, @Valid RateLimiterRuleProperties> rules = new LinkedHashMap<>();

    public RateLimiterType getType() {
        return type;
    }

    public void setType(RateLimiterType type) {
        this.type = type;
    }

    public RedisProperties getRedis() {
        return redis;
    }

    public void setRedis(RedisProperties redis) {
        this.redis = redis;
    }

    public MonitoringProperties getMonitoring() {
        return monitoring;
    }

    public void setMonitoring(MonitoringProperties monitoring) {
        this.monitoring = monitoring;
    }

    public Map<String, RateLimiterRuleProperties> getRules() {
        return rules;
    }

    public void setRules(Map<String, RateLimiterRuleProperties> rules) {
        this.rules = rules;
    }
}
