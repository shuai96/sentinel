package cn.shuai.learn.ratelimiter.monitoring;

import cn.shuai.learn.ratelimiter.core.RateLimiterType;

/**
 * 未被降级捕获的运行时错误事件。
 * <p>
 * 降级异常不会走该事件，而是通过 {@link RateLimiterEvent#getDegradationErrorType()}
 * 传递。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterErrorEvent {

    private final String ruleName;

    private final RateLimiterType type;

    private final Throwable error;

    private final long costNanos;

    public RateLimiterErrorEvent(String ruleName,
                                 RateLimiterType type,
                                 Throwable error,
                                 long costNanos) {
        this.ruleName = ruleName;
        this.type = type;
        this.error = error;
        this.costNanos = costNanos;
    }

    public String getRuleName() {
        return ruleName;
    }

    public RateLimiterType getType() {
        return type;
    }

    public Throwable getError() {
        return error;
    }

    public long getCostNanos() {
        return costNanos;
    }
}
