package cn.shuai.learn.ratelimiter.core;

/**
 * 全局限流实现类型。
 * <p>
 * 启动后固定，不支持运行时切换：切换实现意味着限流状态迁移，
 * 第一版不处理该问题。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public enum RateLimiterType {

    /**
     * 单 JVM 本地限流。
     */
    LOCAL,

    /**
     * 基于 Redis 的分布式限流。
     */
    REDIS
}
