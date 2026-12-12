package cn.shuai.learn.ratelimiter.monitoring;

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
                event.getDegradationErrorType() == null ? "none" : event.getDegradationErrorType()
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

        TimerTags timerTags = new TimerTags(event.getRuleName(), event.getType().name());
        timers.computeIfAbsent(timerTags, t -> meterRegistry.timer(
                EXECUTION_DURATION,
                "rule", t.rule(),
                "type", t.type()
        )).record(event.getCostNanos(), TimeUnit.NANOSECONDS);
    }

    @Override
    public void onError(RateLimiterErrorEvent event) {

        ErrorTags tags = new ErrorTags(
                event.getRuleName(),
                event.getType().name(),
                event.getError().getClass().getSimpleName()
        );
        errorCounters.computeIfAbsent(tags, t -> meterRegistry.counter(
                ERRORS_TOTAL,
                "rule", t.rule(),
                "type", t.type(),
                "error", t.error()
        )).increment();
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
