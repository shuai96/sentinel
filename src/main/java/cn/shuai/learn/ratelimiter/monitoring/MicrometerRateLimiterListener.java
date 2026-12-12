package cn.shuai.learn.ratelimiter.monitoring;

import cn.shuai.learn.ratelimiter.core.RateLimitInfrastructureException;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Micrometer 的内置监听器。
 * <p>
 * 标签只使用低基数字段；不允许出现 userId、phone、ip、deviceId。
 * 指标写入异常由 Executor 统一隔离，不会影响限流决策。
 * <p>
 * 限流是高频路径：Meter 一旦按标签组合创建就不会变化，这里做一层本地缓存，
 * 避免每次请求都重新构造 Tag 数组并走 MeterRegistry 查找。标签组合有限且
 * 固定（rule × type × result × degraded × reason），缓存规模可控。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class MicrometerRateLimiterListener implements RateLimiterListener {

    static final String REQUESTS_TOTAL = "rate_limiter_requests_total";

    static final String EXECUTION_DURATION = "rate_limiter_execution_duration";

    static final String ERRORS_TOTAL = "rate_limiter_errors_total";

    /**
     * {@code degradation_error} 的固定取值集合：只允许这 5 个值，
     * 不会随宿主依赖变化产生新标签。
     */
    static final String DEGRADATION_NONE = "none";

    static final String DEGRADATION_CONNECTION = "connection";

    static final String DEGRADATION_TIMEOUT = "timeout";

    static final String DEGRADATION_PROTOCOL = "protocol";

    static final String DEGRADATION_OTHER = "other";

    private final MeterRegistry meterRegistry;

    private final ConcurrentMap<ResultTags, Counter> requestCounters = new ConcurrentHashMap<>();

    private final ConcurrentMap<TimerTags, Timer> timers = new ConcurrentHashMap<>();

    private final ConcurrentMap<ErrorTags, Counter> errorCounters = new ConcurrentHashMap<>();

    public MicrometerRateLimiterListener(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public void onResult(RateLimiterEvent event) {

        String result = event.isAllowed() ? "allowed" : "denied";
        RejectReason reason = event.getRejectReason();

        ResultTags tags = new ResultTags(
                event.getRuleName(),
                event.getType().name(),
                result,
                Boolean.toString(event.isDegraded()),
                reason == null ? "none" : reason.name(),
                classifyDegradation(event.getDegradationErrorType())
        );
        requestCounters.computeIfAbsent(tags, t -> meterRegistry.counter(
                REQUESTS_TOTAL,
                "rule", t.rule(),
                "type", t.type(),
                "result", t.result(),
                "degraded", t.degraded(),
                "reason", t.reason(),
                "degradation_error", t.degradationError()
        )).increment();

        recordDuration(event.getRuleName(), event.getType().name(), event.getCostNanos());
    }

    @Override
    public void onError(RateLimiterErrorEvent event) {
        ErrorTags tags = new ErrorTags(
                event.getRuleName(),
                event.getType().name(),
                classify(event.getError())
        );
        errorCounters.computeIfAbsent(tags, t -> meterRegistry.counter(
                ERRORS_TOTAL,
                "rule", t.rule(),
                "type", t.type(),
                "error", t.error()
        )).increment();

        /*
         * 异常请求同样计入耗时。Redis 超时这类故障恰恰是最需要观察延迟的场景，
         * 只统计成功结果会让故障期间的 P99 严重失真。这里复用同一组 rule/type
         * 标签的 Timer，不新增标签维度，避免指标基数膨胀。
         */
        recordDuration(event.getRuleName(), event.getType().name(), event.getCostNanos());
    }

    /**
     * 把异常收敛到固定几类。
     * <p>
     * 若直接使用异常简单类名，业务或第三方库引入的自定义异常会让 {@code error}
     * 标签无限膨胀，最终拖垮指标存储。分类只用于监控聚合，不改变异常本身的传播。
     */
    static String classify(Throwable error) {

        if (error instanceof RateLimitInfrastructureException) {
            return "infrastructure";
        }
        if (error instanceof IllegalArgumentException) {
            return "illegal_argument";
        }
        if (error instanceof IllegalStateException) {
            return "illegal_state";
        }
        if (error instanceof NullPointerException) {
            return "null_pointer";
        }
        return "other";
    }

    /**
     * 把降级异常类型收敛到固定几类。
     * <p>
     * 降级类型原先直接取 {@code cause.getClass().getSimpleName()}，一旦宿主引入自定义
     * 数据访问异常或 Redis 客户端升级改了类名，{@code degradation_error} 标签就会不断
     * 产生新取值，指标基数随版本失控。这里按固定分类归一，保留"连接失败 / 超时 /
     * 协议错位"这三种排查最需要区分的语义。
     * <p>
     * 原始的异常类型仍然保留在 {@link RateLimiterEvent#getDegradationErrorType()} 与
     * {@link cn.shuai.learn.ratelimiter.core.RateLimitResult#getDegradationErrorType()} 中，
     * 供业务日志与告警使用，只是不再作为指标标签。
     */
    static String classifyDegradation(String rawErrorType) {

        if (rawErrorType == null || rawErrorType.isBlank()) {
            return DEGRADATION_NONE;
        }

        // 先判超时：RedisCommandTimeoutException 同时包含 Timeout 与 Connection 语义，
        // 但排查时"命令超时"与"连不上"是两种完全不同的故障。
        String name = rawErrorType;
        if (name.contains("Timeout")) {
            return DEGRADATION_TIMEOUT;
        }
        if (name.contains("Connection")) {
            return DEGRADATION_CONNECTION;
        }
        if (name.contains("Infrastructure") || name.contains("Script") || name.contains("Protocol")) {
            return DEGRADATION_PROTOCOL;
        }
        return DEGRADATION_OTHER;
    }

    private void recordDuration(String ruleName, String type, long costNanos) {

        TimerTags timerTags = new TimerTags(ruleName, type);
        timers.computeIfAbsent(timerTags, t -> meterRegistry.timer(
                EXECUTION_DURATION,
                "rule", t.rule(),
                "type", t.type()
        )).record(costNanos, TimeUnit.NANOSECONDS);
    }

    /**
     * 结果计数器标签：全部低基数，用 record 做不可变缓存键。
     */
    private record ResultTags(String rule, String type, String result,
                              String degraded, String reason, String degradationError) {
    }

    /**
     * 耗时 Timer 标签。
     */
    private record TimerTags(String rule, String type) {
    }

    /**
     * 错误计数器标签。
     */
    private record ErrorTags(String rule, String type, String error) {
    }
}
