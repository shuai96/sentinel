package cn.shuai.learn.ratelimiter;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * REDIS 模式装配测试：不连接 Redis，只验证工厂、降级装饰器与超时配置可以正常构建。
 */
@SpringBootTest(classes = TestApplication.class,
        properties = "user-rate-limiter.type=REDIS")
/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimiterRedisWiringTest {

    @Resource(name = "sms-rule")
    private RateLimitExecutor smsExecutor;

    @Test
    void wiresRedisLimiterWithFallback() {
        assertNotNull(smsExecutor);
        assertEquals(RateLimiterType.REDIS, smsExecutor.getType());
    }
}
