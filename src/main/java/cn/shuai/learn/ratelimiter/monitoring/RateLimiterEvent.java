package cn.shuai.learn.ratelimiter.monitoring;

import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.core.RejectReason;

/**
 * 限流结果事件。
 * <p>
 * 只携带规则、类型、结果等低基数信息，禁止放入 userId、手机号、IP 等原始主体，
 * 也不允许把高基数字段作为 Micrometer 标签。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterEvent {

    private final String ruleName;

    private final RateLimiterType type;

    private final boolean allowed;

    private final boolean degraded;

    private final RejectReason rejectReason;

    private final String degradationErrorType;

    private final long costNanos;

    public RateLimiterEvent(String ruleName,
                            RateLimiterType type,
                            boolean allowed,
                            boolean degraded,
                            RejectReason rejectReason,
                            String degradationErrorType,
                            long costNanos) {
        this.ruleName = ruleName;
        this.type = type;
        this.allowed = allowed;
        this.degraded = degraded;
        this.rejectReason = rejectReason;
        this.degradationErrorType = degradationErrorType;
        this.costNanos = costNanos;
    }

    public String getRuleName() {
        return ruleName;
    }

    public RateLimiterType getType() {
        return type;
    }

    public boolean isAllowed() {
        return allowed;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public RejectReason getRejectReason() {
        return rejectReason;
    }

    public String getDegradationErrorType() {
        return degradationErrorType;
    }

    public long getCostNanos() {
        return costNanos;
    }
}
