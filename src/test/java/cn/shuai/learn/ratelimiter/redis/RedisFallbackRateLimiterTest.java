package cn.shuai.learn.ratelimiter.redis;

import cn.shuai.learn.ratelimiter.core.RateLimitInfrastructureException;
import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RateLimiter;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 降级装饰器测试：三种策略 + 故障信息透传。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RedisFallbackRateLimiterTest {

    private static final SubjectKey USER = SubjectKey.user(1L);

    private final RateLimiter failingRedis = subject -> {
        throw new RateLimitInfrastructureException(
                "redis down", new IllegalStateException("Connection refused"));
    };

    @Test
    void shouldFallbackOpen() {
        RedisFallbackRateLimiter limiter = new RedisFallbackRateLimiter(
                failingRedis, null, RedisFallbackStrategy.FAIL_OPEN);

        RateLimitResult result = limiter.acquire(USER);
        assertTrue(result.isAllowed());
        assertTrue(result.isDegraded());
        assertEquals("IllegalStateException", result.getDegradationErrorType());
    }

    @Test
    void shouldFallbackClosed() {
        RedisFallbackRateLimiter limiter = new RedisFallbackRateLimiter(
                failingRedis, null, RedisFallbackStrategy.FAIL_CLOSED);

        RateLimitResult result = limiter.acquire(USER);
        assertFalse(result.isAllowed());
        assertTrue(result.isDegraded());
        assertEquals(RejectReason.REDIS_ERROR, result.getRejectReason());
    }

    @Test
    void shouldFallbackToLocalAndMarkDegraded() {
        RateLimiter local = subject -> RateLimitResult.allow();
        RedisFallbackRateLimiter limiter = new RedisFallbackRateLimiter(
                failingRedis, local, RedisFallbackStrategy.LOCAL_FALLBACK);

        RateLimitResult result = limiter.acquire(USER);
        assertTrue(result.isAllowed());
        assertTrue(result.isDegraded(), "本地降级结果必须标记 degraded");
        assertEquals("IllegalStateException", result.getDegradationErrorType());
    }

    @Test
    void shouldPassThroughNormalResultWithoutDegradation() {
        RateLimiter healthyRedis = subject -> RateLimitResult.allow();
        RedisFallbackRateLimiter limiter = new RedisFallbackRateLimiter(
                healthyRedis, null, RedisFallbackStrategy.FAIL_OPEN);

        RateLimitResult result = limiter.acquire(USER);
        assertTrue(result.isAllowed());
        assertFalse(result.isDegraded());
        assertNull(result.getDegradationErrorType());
    }

    @Test
    void shouldNotFallbackOnNonInfrastructureException() {
        RateLimiter brokenRedis = subject -> {
            throw new IllegalArgumentException("bad argument");
        };
        RedisFallbackRateLimiter limiter = new RedisFallbackRateLimiter(
                brokenRedis, null, RedisFallbackStrategy.FAIL_OPEN);

        assertThrows(IllegalArgumentException.class, () -> limiter.acquire(USER),
                "程序缺陷异常不能被降级掩盖");
    }

    @Test
    void shouldRequireLocalLimiterForLocalFallback() {
        assertThrows(IllegalArgumentException.class,
                () -> new RedisFallbackRateLimiter(failingRedis, null, RedisFallbackStrategy.LOCAL_FALLBACK));
    }
}
