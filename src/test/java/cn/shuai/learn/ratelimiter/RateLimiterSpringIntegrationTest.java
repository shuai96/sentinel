package cn.shuai.learn.ratelimiter;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import cn.shuai.learn.ratelimiter.registry.RateLimiterRegistry;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spring 集成测试：规则 ID 作为 Bean 名按名注入、多规则隔离、Registry 同实例、逻辑停用。
 */
/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
@SpringBootTest(classes = TestApplication.class)
class RateLimiterSpringIntegrationTest {

    @Resource(name = "sms-rule")
    private RateLimitExecutor smsExecutor;

    @Resource(name = "login-rule")
    private RateLimitExecutor loginExecutor;

    @Resource
    private RateLimiterRegistry registry;

    @Test
    void shouldInjectExecutorByRuleName() {
        assertNotNull(smsExecutor);
        assertEquals(RateLimiterType.LOCAL, smsExecutor.getType());
        assertTrue(smsExecutor.tryAcquire(SubjectKey.user(20001L)));
    }

    @Test
    void shouldKeepRulesIsolated() {
        SubjectKey user = SubjectKey.user(20002L);

        // 注册规则窗口=3 次，短信规则窗口=10 次；同一用户跨规则不共享额度
        assertTrue(registry.get("register-rule").tryAcquire(user));
        assertTrue(registry.get("register-rule").tryAcquire(user));
        assertTrue(registry.get("register-rule").tryAcquire(user));
        assertFalse(registry.get("register-rule").tryAcquire(user));
        assertTrue(smsExecutor.tryAcquire(user), "短信规则不受注册规则影响");
    }

    @Test
    void shouldRegistryReturnSameBeanInstance() {
        assertSame(smsExecutor, registry.get("sms-rule"));
        assertSame(loginExecutor, registry.get("login-rule"));
    }

    @Test
    void shouldDisableRuleViaRegistry() {
        RateLimitExecutor attachment = registry.get("attachment-rule");
        assertNotNull(attachment);

        registry.disable("attachment-rule");

        assertNull(registry.get("attachment-rule"), "停用后从 Registry 移除映射");
        assertThrows(cn.shuai.learn.ratelimiter.core.RateLimiterRuleDisabledException.class,
                () -> attachment.acquire(SubjectKey.user(1L)),
                "已注入的 Bean 保留但后续调用抛出停用异常");
    }
}
