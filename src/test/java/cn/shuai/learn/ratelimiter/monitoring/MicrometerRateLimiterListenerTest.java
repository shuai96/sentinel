package cn.shuai.learn.ratelimiter.monitoring;

import cn.shuai.learn.ratelimiter.core.RateLimitInfrastructureException;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 内置 Micrometer 监听器测试：指标标签、降级错误透传、Meter 缓存复用。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class MicrometerRateLimiterListenerTest {

    @Test
    void shouldRecordAllowedResultWithTimer() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        listener.onResult(new RateLimiterEvent(
                "sms-rule", RateLimiterType.LOCAL, true, false, null, null, 1_000L));

        assertEquals(1.0, registry.counter(
                MicrometerRateLimiterListener.REQUESTS_TOTAL,
                "rule", "sms-rule",
                "type", "LOCAL",
                "result", "allowed",
                "degraded", "false",
                "reason", "none",
                "degradation_error", "none"
        ).count());
        assertEquals(1.0, registry.timer(
                MicrometerRateLimiterListener.EXECUTION_DURATION,
                "rule", "sms-rule",
                "type", "LOCAL"
        ).count());
    }

    @Test
    void shouldExposeDegradationErrorAsFixedCategory() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        listener.onResult(new RateLimiterEvent(
                "login-rule", RateLimiterType.REDIS, true, true, null,
                "RedisConnectionFailureException", 500L));

        assertEquals(1.0, registry.counter(
                MicrometerRateLimiterListener.REQUESTS_TOTAL,
                "rule", "login-rule",
                "type", "REDIS",
                "result", "allowed",
                "degraded", "true",
                "reason", "none",
                "degradation_error", MicrometerRateLimiterListener.DEGRADATION_CONNECTION
        ).count());
    }

    /**
     * 降级类型不能直接使用异常类名做标签：宿主升级 Redis 客户端或自定义数据访问异常
     * 都会带来新的类名，指标基数随依赖变化失控。
     */
    @Test
    void shouldClassifyDegradationTypesIntoFixedLabels() {

        assertEquals("none", MicrometerRateLimiterListener.classifyDegradation(null));
        assertEquals("none", MicrometerRateLimiterListener.classifyDegradation("  "));
        assertEquals("connection", MicrometerRateLimiterListener.classifyDegradation(
                "RedisConnectionFailureException"));
        assertEquals("connection", MicrometerRateLimiterListener.classifyDegradation(
                "io.lettuce.core.RedisConnectionException"));
        assertEquals("timeout", MicrometerRateLimiterListener.classifyDegradation(
                "QueryTimeoutException"));
        assertEquals("timeout", MicrometerRateLimiterListener.classifyDegradation(
                "RedisCommandTimeoutException"));
        // 超时同时含 Connection 字样时优先归为 timeout：排查语义是"命令超时"而非"连不上"
        assertEquals("timeout", MicrometerRateLimiterListener.classifyDegradation(
                "RedisCommandTimeoutConnectionException"));
        assertEquals("protocol", MicrometerRateLimiterListener.classifyDegradation(
                "RateLimitInfrastructureException"));
        assertEquals("other", MicrometerRateLimiterListener.classifyDegradation(
                "SomeVendorDataAccessException"));
    }

    /**
     * 不同类名但同类故障应落到同一个 Meter，基数不随异常种类增长。
     */
    @Test
    void shouldCollapseDegradationTypesIntoOneMeter() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        listener.onResult(new RateLimiterEvent(
                "login-rule", RateLimiterType.REDIS, true, true, null,
                "RedisConnectionFailureException", 100L));
        listener.onResult(new RateLimiterEvent(
                "login-rule", RateLimiterType.REDIS, true, true, null,
                "LettuceConnectionException", 100L));

        assertEquals(1, registry.getMeters().stream()
                .map(Meter::getId)
                .filter(id -> id.getName().equals(MicrometerRateLimiterListener.REQUESTS_TOTAL))
                .count(), "同一个连接的两种异常类名应共用一个 Counter");

        assertEquals(2.0, registry.counter(
                MicrometerRateLimiterListener.REQUESTS_TOTAL,
                "rule", "login-rule",
                "type", "REDIS",
                "result", "allowed",
                "degraded", "true",
                "reason", "none",
                "degradation_error", MicrometerRateLimiterListener.DEGRADATION_CONNECTION
        ).count());
    }

    @Test
    void shouldRecordRejectedReasonAndErrorEvent() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        listener.onResult(new RateLimiterEvent(
                "login-rule", RateLimiterType.LOCAL, false, false,
                RejectReason.RATE_LIMITED, null, 100L));
        listener.onError(new RateLimiterErrorEvent(
                "login-rule", RateLimiterType.LOCAL, new IllegalStateException("boom"), 100L));

        assertEquals(1.0, registry.counter(
                MicrometerRateLimiterListener.REQUESTS_TOTAL,
                "rule", "login-rule",
                "type", "LOCAL",
                "result", "denied",
                "degraded", "false",
                "reason", "RATE_LIMITED",
                "degradation_error", "none"
        ).count());
        assertEquals(1.0, registry.counter(
                MicrometerRateLimiterListener.ERRORS_TOTAL,
                "rule", "login-rule",
                "type", "LOCAL",
                "error", "illegal_state"
        ).count());

        // 异常请求同样要计入耗时，否则故障期间的延迟分布缺失
        assertEquals(2.0, registry.timer(
                MicrometerRateLimiterListener.EXECUTION_DURATION,
                "rule", "login-rule",
                "type", "LOCAL"
        ).count(), "结果与异常事件都应记录耗时");
    }

    /**
     * 异常必须收敛到固定分类，否则第三方自定义异常会让 error 标签无限膨胀。
     */
    @Test
    void shouldCollapseErrorTypesIntoFixedLabels() {

        assertEquals("infrastructure", MicrometerRateLimiterListener.classify(
                new RateLimitInfrastructureException("redis down", null)));
        assertEquals("illegal_argument", MicrometerRateLimiterListener.classify(
                new IllegalArgumentException("bad key")));
        assertEquals("illegal_state", MicrometerRateLimiterListener.classify(
                new IllegalStateException("bad state")));
        assertEquals("null_pointer", MicrometerRateLimiterListener.classify(
                new NullPointerException()));
        assertEquals("other", MicrometerRateLimiterListener.classify(
                new RuntimeException("custom")));
    }

    /**
     * 不同自定义异常类型应落到同一个标签值，保证基数不随异常种类增长。
     */
    @Test
    void shouldUseSingleLabelForUnrelatedCustomExceptions() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        listener.onError(new RateLimiterErrorEvent(
                "sms-rule", RateLimiterType.LOCAL, new FooException(), 10L));
        listener.onError(new RateLimiterErrorEvent(
                "sms-rule", RateLimiterType.LOCAL, new BarException(), 10L));

        assertEquals(1, registry.getMeters().stream()
                .map(Meter::getId)
                .filter(id -> id.getName().equals(MicrometerRateLimiterListener.ERRORS_TOTAL))
                .count(), "两个自定义异常应归并为同一个 Meter");

        assertEquals(2.0, registry.counter(
                MicrometerRateLimiterListener.ERRORS_TOTAL,
                "rule", "sms-rule",
                "type", "LOCAL",
                "error", "other"
        ).count());
    }

    private static final class FooException extends RuntimeException {
    }

    private static final class BarException extends RuntimeException {
    }

    @Test
    void shouldReuseCachedMetersForRepeatedTags() {

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerRateLimiterListener listener = new MicrometerRateLimiterListener(registry);

        for (int i = 0; i < 5; i++) {
            listener.onResult(new RateLimiterEvent(
                    "sms-rule", RateLimiterType.LOCAL, true, false, null, null, 1_000L));
        }

        assertEquals(5.0, registry.counter(
                MicrometerRateLimiterListener.REQUESTS_TOTAL,
                "rule", "sms-rule",
                "type", "LOCAL",
                "result", "allowed",
                "degraded", "false",
                "reason", "none",
                "degradation_error", "none"
        ).count());

        long totalMeters = registry.getMeters().stream()
                .map(Meter::getId)
                .filter(id -> id.getName().startsWith("rate_limiter_"))
                .count();
        assertEquals(2L, totalMeters, "同一标签组合应复用同一个 Counter 与 Timer");
    }
}
