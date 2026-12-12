package cn.shuai.learn.ratelimiter.registry;

import cn.shuai.learn.ratelimiter.config.RateLimiterConfigurationException;
import cn.shuai.learn.ratelimiter.config.RateLimiterProperties;
import cn.shuai.learn.ratelimiter.config.RateLimiterRuleProperties;
import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.RateLimiter;
import cn.shuai.learn.ratelimiter.core.SubjectKeyEncoder;
import cn.shuai.learn.ratelimiter.local.LocalUserRateLimiter;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterListener;
import cn.shuai.learn.ratelimiter.redis.RedisFallbackRateLimiter;
import cn.shuai.learn.ratelimiter.redis.RedisFallbackStrategy;
import cn.shuai.learn.ratelimiter.redis.RedisUserRateLimiter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

/**
 * 规则到限流器的创建工厂。
 * <p>
 * 只负责组装底层实现：LOCAL 直接创建本地限流器；REDIS 创建 Redis 限流器并按
 * 配置包裹降级装饰器。本地降级器由装饰器私有持有，不对外暴露。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterFactory {

    private final RateLimiterProperties properties;

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private final ObjectProvider<RateLimiterListener> listenerProvider;

    private volatile SubjectKeyEncoder subjectKeyEncoder;

    public RateLimiterFactory(RateLimiterProperties properties,
                              ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                              ObjectProvider<RateLimiterListener> listenerProvider) {
        this.properties = properties;
        this.redisTemplateProvider = redisTemplateProvider;
        this.listenerProvider = listenerProvider;
    }

    /**
     * 为指定规则创建业务入口。
     */
    public RateLimitExecutor createExecutor(String ruleName, RateLimiterRuleProperties rule) {

        List<RateLimiterListener> listeners = listenerProvider.orderedStream().toList();

        RateLimiter limiter = switch (properties.getType()) {
            case LOCAL -> createLocal(rule);
            case REDIS -> createWithFallback(ruleName, rule);
        };

        return new RateLimitExecutor(ruleName, properties.getType(), limiter, listeners);
    }

    public RateLimiter createLocal(RateLimiterRuleProperties rule) {
        return new LocalUserRateLimiter(
                rule.getMaxRequestsCount(),
                rule.getWindowSizeSeconds(),
                rule.getLockSizeSeconds(),
                rule.getIdleTimeoutSeconds()
        );
    }

    public RateLimiter createRedis(String ruleName, RateLimiterRuleProperties rule) {

        StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
        if (redisTemplate == null) {
            throw new RateLimiterConfigurationException(
                    "type=REDIS 时需要 StringRedisTemplate，请确认已引入 spring-boot-starter-data-redis"
            );
        }

        return new RedisUserRateLimiter(
                ruleName,
                rule,
                properties.getRedis().getKeyPrefix(),
                redisTemplate,
                subjectKeyEncoder()
        );
    }

    public RateLimiter createWithFallback(String ruleName, RateLimiterRuleProperties rule) {

        RedisFallbackStrategy strategy = properties.getRedis().getFallbackStrategy();

        RateLimiter localFallback = strategy == RedisFallbackStrategy.LOCAL_FALLBACK
                ? createLocal(rule)
                : null;

        return new RedisFallbackRateLimiter(createRedis(ruleName, rule), localFallback, strategy);
    }

    /**
     * 编码器在 REDIS 模式下才需要，且全规则共用一个密钥。
     */
    private SubjectKeyEncoder subjectKeyEncoder() {

        SubjectKeyEncoder encoder = this.subjectKeyEncoder;
        if (encoder == null) {
            synchronized (this) {
                encoder = this.subjectKeyEncoder;
                if (encoder == null) {
                    encoder = new SubjectKeyEncoder(properties.getRedis().getSubjectKey().getSecret());
                    this.subjectKeyEncoder = encoder;
                }
            }
        }
        return encoder;
    }
}
