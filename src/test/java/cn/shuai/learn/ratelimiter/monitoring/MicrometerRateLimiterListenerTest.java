package cn.shuai.learn.ratelimiter.monitoring;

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
    void shouldExposeDegradationErrorAsTag() {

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
                "degradation_error", "RedisConnectionFailureException"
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
                "error", "IllegalStateException"
        ).count());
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
