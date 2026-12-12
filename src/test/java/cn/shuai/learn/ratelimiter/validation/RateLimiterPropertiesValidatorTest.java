package cn.shuai.learn.ratelimiter.validation;

import cn.shuai.learn.ratelimiter.config.RateLimiterConfigurationException;
import cn.shuai.learn.ratelimiter.config.RateLimiterProperties;
import cn.shuai.learn.ratelimiter.config.RateLimiterRuleProperties;
import cn.shuai.learn.ratelimiter.core.RateLimiterConstants;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import cn.shuai.learn.ratelimiter.redis.RedisFallbackStrategy;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimiterPropertiesValidatorTest {

    private final RateLimiterPropertiesValidator validator = new RateLimiterPropertiesValidator();

    private static RateLimiterProperties localProperties(String ruleName) {

        RateLimiterProperties properties = new RateLimiterProperties();
        properties.setType(RateLimiterType.LOCAL);

        Map<String, RateLimiterRuleProperties> rules = new LinkedHashMap<>();
        rules.put(ruleName, rule(60, 0, 3600));
        properties.setRules(rules);

        return properties;
    }

    private static RateLimiterRuleProperties rule(long window, long lock, long idle) {
        RateLimiterRuleProperties rule = new RateLimiterRuleProperties();
        rule.setMaxRequestsCount(10);
        rule.setWindowSizeSeconds(window);
        rule.setLockSizeSeconds(lock);
        rule.setIdleTimeoutSeconds(idle);
        return rule;
    }

    private static RateLimiterProperties redisProperties() {

        RateLimiterProperties properties = localProperties("sms-rule");
        properties.setType(RateLimiterType.REDIS);
        properties.getRedis().setFallbackStrategy(RedisFallbackStrategy.LOCAL_FALLBACK);
        properties.getRedis().getSubjectKey().setAlgorithm("HMAC_SHA256");
        properties.getRedis().getSubjectKey().setSecret("0123456789abcdef0123456789abcdef");

        return properties;
    }

    @Test
    void acceptsValidLocalConfiguration() {
        assertDoesNotThrow(() -> validator.validate(localProperties("sms-rule")));
    }

    @Test
    void acceptsRuleNameWithLettersDigitsAndSeparators() {
        assertDoesNotThrow(() -> validator.validate(localProperties("sms_rule-2")));
    }

    @Test
    void rejectsRuleNameStartingWithDigit() {
        assertThrows(RateLimiterConfigurationException.class,
                () -> validator.validate(localProperties("1sms-rule")));
    }

    @Test
    void rejectsRuleNameWithIllegalSeparator() {
        assertThrows(RateLimiterConfigurationException.class,
                () -> validator.validate(localProperties("sms:rule")));
        assertThrows(RateLimiterConfigurationException.class,
                () -> validator.validate(localProperties("sms rule")));
    }

    @Test
    void rejectsWindowOverUpperLimit() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().get("sms-rule").setWindowSizeSeconds(RateLimiterConstants.MAX_WINDOW_SECONDS + 1);

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void rejectsLockOverUpperLimit() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().get("sms-rule").setLockSizeSeconds(RateLimiterConstants.MAX_LOCK_SECONDS + 1);

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void rejectsMissingType() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.setType(null);

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void rejectsEmptyRules() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().clear();

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void acceptsValidRedisConfiguration() {
        assertDoesNotThrow(() -> validator.validate(redisProperties()));
    }

    @Test
    void redisRequiresSecret() {
        RateLimiterProperties properties = redisProperties();
        properties.getRedis().getSubjectKey().setSecret(null);

        RateLimiterConfigurationException error = assertThrows(
                RateLimiterConfigurationException.class, () -> validator.validate(properties));
        assertTrue(error.getMessage().contains("secret"));
    }

    @Test
    void redisRequiresSecretOfAtLeast32Bytes() {
        RateLimiterProperties properties = redisProperties();
        properties.getRedis().getSubjectKey().setSecret("0123456789abcdef0123456789abcde");

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void redisRejectsUnsupportedAlgorithm() {
        RateLimiterProperties properties = redisProperties();
        properties.getRedis().getSubjectKey().setAlgorithm("HMAC_SHA1");

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void redisRejectsIllegalKeyPrefix() {
        RateLimiterProperties properties = redisProperties();
        properties.getRedis().setKeyPrefix("app rate-limit");

        assertThrows(RateLimiterConfigurationException.class, () -> validator.validate(properties));
    }

    @Test
    void localModeDoesNotRequireHmacSecret() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRedis().getSubjectKey().setSecret(null);

        assertDoesNotThrow(() -> validator.validate(properties));
    }

    @Test
    void rejectsIdleTimeoutOverUpperLimit() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().get("sms-rule")
                .setIdleTimeoutSeconds(RateLimiterConstants.MAX_TIME_SECONDS + 1);

        RateLimiterConfigurationException error = assertThrows(
                RateLimiterConfigurationException.class, () -> validator.validate(properties));
        assertTrue(error.getMessage().contains("idleTimeoutSeconds"),
                "错误信息应指明具体字段，便于定位配置项");
    }

    @Test
    void acceptsIdleTimeoutAtUpperLimit() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().get("sms-rule")
                .setIdleTimeoutSeconds(RateLimiterConstants.MAX_TIME_SECONDS);

        assertDoesNotThrow(() -> validator.validate(properties));
    }

    @Test
    void idleTimeoutSmallerThanWindowIsOnlyWarning() {
        RateLimiterProperties properties = localProperties("sms-rule");
        properties.getRules().get("sms-rule").setWindowSizeSeconds(600L);
        properties.getRules().get("sms-rule").setIdleTimeoutSeconds(300L);

        assertDoesNotThrow(() -> validator.validate(properties));
    }
}
