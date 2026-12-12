package cn.shuai.learn.ratelimiter.redis;

/**
 * Redis 故障时的降级策略。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public enum RedisFallbackStrategy {

    /**
     * 放行：业务可用性优先。
     */
    FAIL_OPEN,

    /**
     * 拒绝：安全保护优先。
     */
    FAIL_CLOSED,

    /**
     * 使用本地限流：尽力保护，额度与 Redis 模式下不完全一致。
     */
    LOCAL_FALLBACK
}
