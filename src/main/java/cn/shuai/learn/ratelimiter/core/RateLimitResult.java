package cn.shuai.learn.ratelimiter.core;

import java.util.Objects;

/**
 * 一次限流判断的结果。
 * <p>
 * 不可变对象：业务只能读取，不能修改限流决策。所有实例统一通过静态工厂创建。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public final class RateLimitResult {

    /**
     * 是否允许请求。
     */
    private final boolean allowed;

    /**
     * 是否发生了降级。
     */
    private final boolean degraded;

    /**
     * 拒绝原因，放行时为 null。
     */
    private final RejectReason rejectReason;

    /**
     * 建议重试时间，单位毫秒；无建议时为 null。
     */
    private final Long retryAfterMillis;

    /**
     * 触发降级的基础设施异常类型；正常请求为 null。
     */
    private final String degradationErrorType;

    private RateLimitResult(boolean allowed,
                            boolean degraded,
                            RejectReason rejectReason,
                            Long retryAfterMillis,
                            String degradationErrorType) {
        this.allowed = allowed;
        this.degraded = degraded;
        this.rejectReason = rejectReason;
        this.retryAfterMillis = retryAfterMillis;
        this.degradationErrorType = degradationErrorType;
    }

    /**
     * 正常放行。
     */
    public static RateLimitResult allow() {
        return new RateLimitResult(true, false, null, null, null);
    }

    /**
     * 正常拒绝（滑动窗口或锁定触发）。
     *
     * @param reason           拒绝原因，不能为空
     * @param retryAfterMillis 建议重试时间，可为 null
     */
    public static RateLimitResult reject(RejectReason reason, Long retryAfterMillis) {
        Objects.requireNonNull(reason, "reason 不能为空");
        return new RateLimitResult(false, false, reason, retryAfterMillis, null);
    }

    /**
     * 降级后放行（FAIL_OPEN）。
     */
    public static RateLimitResult fallbackAllowed(String errorType) {
        return new RateLimitResult(true, true, null, null, errorType);
    }

    /**
     * 降级后拒绝（FAIL_CLOSED）。
     */
    public static RateLimitResult fallbackRejected(String errorType) {
        return new RateLimitResult(false, true, RejectReason.REDIS_ERROR, null, errorType);
    }

    /**
     * 把已有结果标记为降级。
     * <p>
     * 用于 LOCAL_FALLBACK：本地限流器给出正常结果，但该结果是在 Redis
     * 故障期间产生的，需要让业务与监控感知。
     *
     * @param errorType 基础设施异常类型
     */
    public RateLimitResult asDegraded(String errorType) {
        return new RateLimitResult(
                allowed,
                true,
                rejectReason,
                retryAfterMillis,
                degradationErrorType != null ? degradationErrorType : errorType
        );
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

    public Long getRetryAfterMillis() {
        return retryAfterMillis;
    }

    public String getDegradationErrorType() {
        return degradationErrorType;
    }

    @Override
    public String toString() {
        return "RateLimitResult{"
                + "allowed=" + allowed
                + ", degraded=" + degraded
                + ", rejectReason=" + rejectReason
                + ", retryAfterMillis=" + retryAfterMillis
                + ", degradationErrorType='" + degradationErrorType + '\''
                + '}';
    }
}
