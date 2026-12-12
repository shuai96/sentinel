package cn.shuai.learn.ratelimiter.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 单条限流规则。
 * <p>
 * 字段上限、规则 ID 格式、LOCAL/REDIS 差异等跨字段约束由
 * {@link cn.shuai.learn.ratelimiter.validation.RateLimiterPropertiesValidator} 负责。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterRuleProperties {

    /**
     * 窗口允许的最大请求数。
     */
    @NotNull
    @Min(1)
    private Integer maxRequestsCount;

    /**
     * 滑动窗口长度，单位：秒。
     */
    @NotNull
    @Min(1)
    private Long windowSizeSeconds;

    /**
     * 超限后的锁定时间，单位：秒；0 表示只做滑动窗口限流。
     */
    @NotNull
    @Min(0)
    private Long lockSizeSeconds = 0L;

    /**
     * 本地窗口空闲回收时间，单位：秒。
     */
    @NotNull
    @Min(1)
    private Long idleTimeoutSeconds = 3600L;

    public Integer getMaxRequestsCount() {
        return maxRequestsCount;
    }

    public void setMaxRequestsCount(Integer maxRequestsCount) {
        this.maxRequestsCount = maxRequestsCount;
    }

    public Long getWindowSizeSeconds() {
        return windowSizeSeconds;
    }

    public void setWindowSizeSeconds(Long windowSizeSeconds) {
        this.windowSizeSeconds = windowSizeSeconds;
    }

    public Long getLockSizeSeconds() {
        return lockSizeSeconds;
    }

    public void setLockSizeSeconds(Long lockSizeSeconds) {
        this.lockSizeSeconds = lockSizeSeconds;
    }

    public Long getIdleTimeoutSeconds() {
        return idleTimeoutSeconds;
    }

    public void setIdleTimeoutSeconds(Long idleTimeoutSeconds) {
        this.idleTimeoutSeconds = idleTimeoutSeconds;
    }
}
