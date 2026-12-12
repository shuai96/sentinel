package cn.shuai.learn.ratelimiter.core;

/**
 * 请求被拒绝的原因。
 * <p>
 * 规则停用不使用枚举表达，而是抛出独立的
 * {@link RateLimiterRuleDisabledException}。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public enum RejectReason {

    /**
     * 正常触发限流。
     */
    RATE_LIMITED,

    /**
     * Redis 故障且降级策略为 FAIL_CLOSED。
     */
    REDIS_ERROR
}
