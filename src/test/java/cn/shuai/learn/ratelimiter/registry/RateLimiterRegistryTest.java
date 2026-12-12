package cn.shuai.learn.ratelimiter.registry;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RateLimiter;
import cn.shuai.learn.ratelimiter.core.RateLimiterRuleDisabledException;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 注册表停用语义测试。
 * <p>
 * 重点固定"先置停用、后移除映射"的顺序：只要读到 disabled 标记，
 * 任何仍持有 Executor 引用的调用方都必须被拒绝。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimiterRegistryTest {

    private static final SubjectKey USER = SubjectKey.user(10001L);

    private static RateLimitExecutor executor(String ruleName) {
        RateLimiter limiter = subjectKey -> RateLimitResult.allow();
        return new RateLimitExecutor(ruleName, RateLimiterType.LOCAL, limiter, List.of());
    }

    @Test
    void disableMarksExecutorBeforeRemovingMapping() {

        RateLimitExecutor executor = executor("sms-rule");
        RateLimiterRegistry registry = new RateLimiterRegistry(Map.of("sms-rule", executor));

        registry.disable("sms-rule");

        assertTrue(executor.isDisabled(), "停用标记必须先落下去");
        assertNull(registry.get("sms-rule"));
        assertFalse(registry.contains("sms-rule"));
    }

    /**
     * 停用后，即使调用方仍持有原 Executor 引用，也必须拒绝。
     * 这是"先置停用"带来的直接收益，也是旧实现存在短暂窗口的地方。
     */
    @Test
    void disabledExecutorRejectsCallsFromHeldReference() {

        RateLimitExecutor executor = executor("sms-rule");
        RateLimiterRegistry registry = new RateLimiterRegistry(Map.of("sms-rule", executor));

        assertTrue(executor.acquire(USER).isAllowed(), "停用前正常放行");

        registry.disable("sms-rule");

        assertThrows(RateLimiterRuleDisabledException.class,
                () -> executor.acquire(USER),
                "持有引用的调用方必须感知停用");
    }

    @Test
    void disableIsIdempotent() {

        RateLimitExecutor executor = executor("sms-rule");
        RateLimiterRegistry registry = new RateLimiterRegistry(Map.of("sms-rule", executor));

        registry.disable("sms-rule");

        assertDoesNotThrow(() -> registry.disable("sms-rule"));
        assertTrue(executor.isDisabled());
    }

    @Test
    void disableUnknownRuleDoesNotThrow() {

        RateLimiterRegistry registry = new RateLimiterRegistry(Map.of());

        assertDoesNotThrow(() -> registry.disable("missing-rule"));
    }

    @Test
    void getReturnsSameExecutorInstance() {

        RateLimitExecutor executor = executor("sms-rule");
        RateLimiterRegistry registry = new RateLimiterRegistry(Map.of("sms-rule", executor));

        assertSame(executor, registry.get("sms-rule"));
    }
}
