package cn.shuai.learn.ratelimiter.redis;

import cn.shuai.learn.ratelimiter.config.RateLimiterRuleProperties;
import cn.shuai.learn.ratelimiter.core.RateLimitInfrastructureException;
import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Redis 脚本返回协议解析测试。
 * <p>
 * 只验证 {@code [allowed, retryAfterMillis, resultCode]} 的解析语义，不连接 Redis。
 * 真实 Redis 下的原子性、窗口边界与 Key TTL 属于集成测试范畴，当前环境无 Docker，
 * 尚未覆盖（已在 README「已知限制」中记录）。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RedisUserRateLimiterResultTest {

    private static RedisUserRateLimiter limiter() {

        RateLimiterRuleProperties rule = new RateLimiterRuleProperties();
        rule.setMaxRequestsCount(5);
        rule.setWindowSizeSeconds(60L);
        rule.setLockSizeSeconds(10L);

        // 仅用于解析返回值，不需要真实的 RedisTemplate 与编码器
        return new RedisUserRateLimiter("sms-rule", rule, "app:rate-limit", null, null);
    }

    @Test
    void parsesAllowedReply() {

        RateLimitResult result = limiter().toResult(List.of(1L, 0L, 0L));

        assertTrue(result.isAllowed());
    }

    @Test
    void parsesLockedReply() {

        RateLimitResult result = limiter().toResult(List.of(0L, 1500L, 1L));

        assertFalse(result.isAllowed());
        assertEquals(RejectReason.RATE_LIMITED, result.getRejectReason());
        assertEquals(1500L, result.getRetryAfterMillis());
    }

    @Test
    void parsesThresholdReply() {

        RateLimitResult result = limiter().toResult(List.of(0L, 4200L, 2L));

        assertFalse(result.isAllowed());
        assertEquals(RejectReason.RATE_LIMITED, result.getRejectReason());
        assertEquals(4200L, result.getRetryAfterMillis());
    }

    /**
     * 结果码 3 表示锁定 Key 缺少 TTL、脚本已补写。本次仍按锁定拒绝，
     * 但不应被当成普通拒绝静默处理。
     */
    @Test
    void repairedLockKeyStillRejects() {

        RateLimitResult result = limiter().toResult(List.of(0L, 10_000L, 3L));

        assertFalse(result.isAllowed());
        assertEquals(RejectReason.RATE_LIMITED, result.getRejectReason());
        assertEquals(10_000L, result.getRetryAfterMillis());
    }

    /**
     * 未知结果码意味着脚本与 Java 侧协议错位，必须暴露为基础设施异常，
     * 否则会被误读成正常限流拒绝，掩盖真实故障。
     */
    @Test
    void rejectsUnknownResultCode() {

        assertThrows(RateLimitInfrastructureException.class,
                () -> limiter().toResult(List.of(0L, 0L, 99L)));
    }

    /**
     * allowed=0 却返回结果码 0（放行），属于自相矛盾的返回值。
     */
    @Test
    void rejectsContradictoryAllowedFlag() {

        assertThrows(RateLimitInfrastructureException.class,
                () -> limiter().toResult(List.of(0L, 0L, 0L)));
    }

    @Test
    void rejectsMalformedReply() {

        assertThrows(RateLimitInfrastructureException.class,
                () -> limiter().toResult(null));
        assertThrows(RateLimitInfrastructureException.class,
                () -> limiter().toResult(List.of(1L, 0L)));
        assertThrows(RateLimitInfrastructureException.class,
                () -> limiter().toResult(List.of("not-a-number", "0", "0")));
    }

    /**
     * 非 Lettuce 序列化器可能把数值返回成 String，解析需保持兼容。
     */
    @Test
    void parsesStringEncodedReply() {

        assertTrue(limiter().toResult(List.of("1", "0", "0")).isAllowed());

        RateLimitResult result = limiter().toResult(List.of("0", "800", "2"));
        assertFalse(result.isAllowed());
        assertEquals(800L, result.getRetryAfterMillis());
    }

    /**
     * 负的建议重试时间不应透传给调用方。
     */
    @Test
    void clampsNegativeRetryAfter() {

        RateLimitResult result = limiter().toResult(List.of(0L, -5L, 2L));

        assertFalse(result.isAllowed());
        assertEquals(0L, result.getRetryAfterMillis());
    }
}
