package cn.shuai.learn.ratelimiter.monitoring;

/**
 * 限流事件监听器。
 * <p>
 * 只由 {@link cn.shuai.learn.ratelimiter.core.RateLimitExecutor} 调用。
 * 实现类抛出的运行时异常会被隔离，不会影响限流结果。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public interface RateLimiterListener {

    /**
     * 限流判断正常完成（包括正常放行、正常拒绝、降级后放行/拒绝）。
     */
    void onResult(RateLimiterEvent event);

    /**
     * 限流判断抛出未降级的运行时异常。
     */
    void onError(RateLimiterErrorEvent event);
}
