package cn.shuai.learn.ratelimiter.redis;

import cn.shuai.learn.ratelimiter.core.RateLimitInfrastructureException;
import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RateLimiter;
import cn.shuai.learn.ratelimiter.core.SubjectKey;

/**
 * Redis 限流降级装饰器。
 * <p>
 * 只捕获 {@link RateLimitInfrastructureException}，把降级逻辑与 Redis Lua、
 * LOCAL 算法彻底分开。本地降级器由本类私有持有，不注册为 Spring Bean，
 * 也不进入 Registry。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RedisFallbackRateLimiter implements RateLimiter {

    private final RateLimiter redisLimiter;

    private final RateLimiter localFallbackLimiter;

    private final RedisFallbackStrategy strategy;

    public RedisFallbackRateLimiter(RateLimiter redisLimiter,
                                    RateLimiter localFallbackLimiter,
                                    RedisFallbackStrategy strategy) {

        if (strategy == RedisFallbackStrategy.LOCAL_FALLBACK && localFallbackLimiter == null) {
            throw new IllegalArgumentException("LOCAL_FALLBACK 必须提供本地降级限流器");
        }

        this.redisLimiter = redisLimiter;
        this.localFallbackLimiter = localFallbackLimiter;
        this.strategy = strategy;
    }

    @Override
    public RateLimitResult acquire(SubjectKey subjectKey) {
        try {
            return redisLimiter.acquire(subjectKey);
        } catch (RateLimitInfrastructureException e) {
            return fallback(e, subjectKey);
        }
    }

    private RateLimitResult fallback(RateLimitInfrastructureException error, SubjectKey subjectKey) {

        String errorType = error.getCause() == null
                ? error.getClass().getSimpleName()
                : error.getCause().getClass().getSimpleName();

        return switch (strategy) {
            case FAIL_OPEN -> RateLimitResult.fallbackAllowed(errorType);
            case FAIL_CLOSED -> RateLimitResult.fallbackRejected(errorType);
            case LOCAL_FALLBACK -> localFallbackLimiter.acquire(subjectKey).asDegraded(errorType);
        };
    }
}
