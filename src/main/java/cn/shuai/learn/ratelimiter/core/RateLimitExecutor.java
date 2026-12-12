package cn.shuai.learn.ratelimiter.core;

import cn.shuai.learn.ratelimiter.monitoring.RateLimiterErrorEvent;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterEvent;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 业务入口，聚合限流的横切能力。
 * <p>
 * 自身不实现任何限流算法，只负责：规则停用检查、参数校验、耗时统计、
 * 调用底层 {@link RateLimiter}、Listener 事件分发与异常隔离。
 * <p>
 * 注意：Redis 降级捕获的异常不会进入本类的 catch 分支，降级故障信息
 * 通过 {@link RateLimitResult#getDegradationErrorType()} 传递。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimitExecutor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitExecutor.class);

    /**
     * Listener 异常日志的最小输出间隔，避免日志风暴。
     */
    private static final long LISTENER_ERROR_LOG_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final String ruleName;

    private final RateLimiterType type;

    private final RateLimiter rateLimiter;

    private final List<RateLimiterListener> listeners;

    private final AtomicLong lastListenerErrorLogNanos = new AtomicLong();

    /**
     * 运行时可逻辑停用；第一版不删除 Spring Bean。
     */
    private volatile boolean disabled;

    public RateLimitExecutor(String ruleName,
                             RateLimiterType type,
                             RateLimiter rateLimiter,
                             List<RateLimiterListener> listeners) {
        this.ruleName = Objects.requireNonNull(ruleName, "ruleName 不能为空");
        this.type = Objects.requireNonNull(type, "type 不能为空");
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter 不能为空");
        this.listeners = List.copyOf(Objects.requireNonNull(listeners, "listeners 不能为空"));
    }

    /**
     * 执行一次限流判断。
     *
     * @throws RateLimiterRuleDisabledException 规则已停用
     */
    public RateLimitResult acquire(SubjectKey subjectKey) {

        if (disabled) {
            throw new RateLimiterRuleDisabledException(ruleName);
        }

        if (subjectKey == null) {
            throw new IllegalArgumentException("subjectKey 不能为空");
        }

        long start = System.nanoTime();

        try {
            RateLimitResult result = rateLimiter.acquire(subjectKey);
            long costNanos = System.nanoTime() - start;
            publishResult(result, costNanos);
            return result;
        } catch (RuntimeException e) {
            long costNanos = System.nanoTime() - start;
            publishError(e, costNanos);
            throw e;
        }
    }

    /**
     * 只关心是否放行的简化入口。
     */
    public boolean tryAcquire(SubjectKey subjectKey) {
        return acquire(subjectKey).isAllowed();
    }

    /**
     * 逻辑停用当前规则。
     */
    public void disable() {
        this.disabled = true;
        log.info("限流规则已停用: {}", ruleName);
    }

    public boolean isDisabled() {
        return disabled;
    }

    public String getRuleName() {
        return ruleName;
    }

    public RateLimiterType getType() {
        return type;
    }

    private void publishResult(RateLimitResult result, long costNanos) {

        if (listeners.isEmpty()) {
            return;
        }

        RateLimiterEvent event = new RateLimiterEvent(
                ruleName,
                type,
                result.isAllowed(),
                result.isDegraded(),
                result.getRejectReason(),
                result.getDegradationErrorType(),
                costNanos
        );

        for (RateLimiterListener listener : listeners) {
            try {
                listener.onResult(event);
            } catch (RuntimeException e) {
                // 监听器故障不能改变限流结果，也不能打断其他监听器。
                logListenerFailure("onResult", e);
            }
        }
    }

    private void publishError(RuntimeException error, long costNanos) {

        if (listeners.isEmpty()) {
            return;
        }

        RateLimiterErrorEvent event = new RateLimiterErrorEvent(ruleName, type, error, costNanos);

        for (RateLimiterListener listener : listeners) {
            try {
                listener.onError(event);
            } catch (RuntimeException e) {
                logListenerFailure("onError", e);
            }
        }
    }

    /**
     * 单实例日志限频：AtomicLong + CAS，同一时间窗口内只输出一条告警。
     */
    private void logListenerFailure(String callback, RuntimeException error) {

        long now = System.nanoTime();
        long last = lastListenerErrorLogNanos.get();

        if (last != 0 && now - last < LISTENER_ERROR_LOG_INTERVAL_NANOS) {
            return;
        }

        if (!lastListenerErrorLogNanos.compareAndSet(last, now)) {
            return;
        }

        log.warn("限流监听器 {} 执行异常，规则={}，错误={}", callback, ruleName, error.toString());
    }
}
