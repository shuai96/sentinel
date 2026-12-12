package cn.shuai.learn.ratelimiter;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import cn.shuai.learn.ratelimiter.monitoring.MicrometerRateLimiterListener;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * monitoring.enabled=false 时只关闭内置 Micrometer 监听器，限流本身仍可用。
 */
@SpringBootTest(classes = TestApplication.class,
        properties = "user-rate-limiter.monitoring.enabled=false")
/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimiterMonitoringDisabledTest {

    @Resource(name = "sms-rule")
    private RateLimitExecutor smsExecutor;

    @Resource
    private ApplicationContext applicationContext;

    @Test
    void disablesBuiltInMicrometerListenerOnly() {
        assertFalse(applicationContext.getBeansOfType(MicrometerRateLimiterListener.class)
                .containsKey("micrometerRateLimiterListener"));

        assertNotNull(smsExecutor);
        assertTrue(smsExecutor.tryAcquire(SubjectKey.user(777777L)));
    }
}
