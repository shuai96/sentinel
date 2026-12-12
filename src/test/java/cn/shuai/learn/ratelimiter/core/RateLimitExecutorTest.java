package cn.shuai.learn.ratelimiter.core;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.RateLimiterRuleDisabledException;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterErrorEvent;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterEvent;
import cn.shuai.learn.ratelimiter.monitoring.RateLimiterListener;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Executor 横切能力测试：事件分发、Listener 异常隔离、规则停用、降级信息传递。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimitExecutorTest {

    @Test
    void shouldPublishResultAndPropagateDegradationErrorType() {
        RecordingListener listener = new RecordingListener();
        RateLimiter limiter = subject -> RateLimitResult.fallbackAllowed("RedisConnectionFailureException");

        RateLimitExecutor executor = new RateLimitExecutor(
                "sms-rule", RateLimiterType.REDIS, limiter, List.of(listener));

        RateLimitResult result = executor.acquire(SubjectKey.user(1L));

        assertTrue(result.isAllowed());
        assertTrue(result.isDegraded());
        assertEquals("RedisConnectionFailureException", result.getDegradationErrorType());
        assertEquals(1, listener.results.get());
        assertEquals("RedisConnectionFailureException",
                listener.lastEvent.get().getDegradationErrorType());
    }

    @Test
    void shouldIsolateListenerExceptionAndStillReturnResult() {
        RateLimiterListener broken = new RateLimiterListener() {
            @Override
            public void onResult(RateLimiterEvent event) {
                throw new IllegalStateException("listener failure");
            }

            @Override
            public void onError(RateLimiterErrorEvent event) {
            }
        };
        RecordingListener healthy = new RecordingListener();

        RateLimitExecutor executor = new RateLimitExecutor(
                "login-rule", RateLimiterType.LOCAL,
                subject -> RateLimitResult.allow(), List.of(broken, healthy));

        assertTrue(executor.tryAcquire(SubjectKey.user(1L)));
        assertEquals(1, healthy.results.get(), "失败的监听器不能阻断后续监听器");
    }

    @Test
    void shouldPublishErrorAndRethrow() {
        RecordingListener listener = new RecordingListener();
        RuntimeException boom = new IllegalStateException("boom");
        RateLimiter limiter = subject -> {
            throw boom;
        };

        RateLimitExecutor executor = new RateLimitExecutor(
                "login-rule", RateLimiterType.LOCAL, limiter, List.of(listener));

        assertSame(boom, assertThrows(IllegalStateException.class,
                () -> executor.acquire(SubjectKey.user(1L))));
        assertEquals(1, listener.errors.get());
        assertSame(boom, listener.lastError.get().getError());
    }

    @Test
    void shouldThrowWhenRuleDisabled() {
        RateLimitExecutor executor = new RateLimitExecutor(
                "sms-rule", RateLimiterType.LOCAL,
                subject -> RateLimitResult.allow(), List.of());

        executor.disable();
        assertThrows(RateLimiterRuleDisabledException.class,
                () -> executor.acquire(SubjectKey.user(1L)));
    }

    @Test
    void shouldRejectNullSubject() {
        RateLimitExecutor executor = new RateLimitExecutor(
                "sms-rule", RateLimiterType.LOCAL,
                subject -> RateLimitResult.allow(), List.of());
        assertThrows(IllegalArgumentException.class, () -> executor.acquire(null));
    }

    private static class RecordingListener implements RateLimiterListener {
        private final AtomicInteger results = new AtomicInteger();
        private final AtomicInteger errors = new AtomicInteger();
        private final AtomicReference<RateLimiterEvent> lastEvent = new AtomicReference<>();
        private final AtomicReference<RateLimiterErrorEvent> lastError = new AtomicReference<>();

        @Override
        public void onResult(RateLimiterEvent event) {
            results.incrementAndGet();
            lastEvent.set(event);
        }

        @Override
        public void onError(RateLimiterErrorEvent event) {
            errors.incrementAndGet();
            lastError.set(event);
        }
    }
}
