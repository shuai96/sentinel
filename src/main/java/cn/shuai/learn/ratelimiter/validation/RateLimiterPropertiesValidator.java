package cn.shuai.learn.ratelimiter.validation;

import cn.shuai.learn.ratelimiter.config.RateLimiterConfigurationException;
import cn.shuai.learn.ratelimiter.config.RateLimiterProperties;
import cn.shuai.learn.ratelimiter.config.RateLimiterRuleProperties;
import cn.shuai.learn.ratelimiter.config.RedisProperties;
import cn.shuai.learn.ratelimiter.config.SubjectKeyProperties;
import cn.shuai.learn.ratelimiter.core.RateLimiterConstants;
import cn.shuai.learn.ratelimiter.core.RateLimiterType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 配置的跨字段与语义校验。
 * <p>
 * 字段级约束由 Bean Validation 完成，这里负责规则 ID 格式、时间上限、
 * LOCAL/REDIS 差异、HMAC 密钥、Redis Key 前缀等约束。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterPropertiesValidator {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterPropertiesValidator.class);

    /**
     * 规则 ID 同时作为 Spring Bean 名和 Redis Key 维度，限制为字母开头。
     */
    private static final Pattern RULE_NAME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_-]{0,63}$");

    /**
     * Key 前缀只允许常见分隔字符，禁止空格、花括号等会破坏 Key 结构的字符。
     */
    private static final Pattern KEY_PREFIX_PATTERN = Pattern.compile("^[a-zA-Z0-9._:-]+$");

    private static final String SUPPORTED_ALGORITHM = "HMAC_SHA256";

    private static final int MIN_SECRET_BYTES = 32;

    /**
     * 配置模板中的开发默认密钥。长度合法但内容公开，生产环境必须替换，
     * 否则 HMAC 摘要可被任意构造，Redis Key 隔离形同虚设。
     */
    private static final String DEV_DEFAULT_SECRET = "dev-only-secret-change-me-0123456789abcdef";

    public void validate(RateLimiterProperties properties) {

        if (properties.getType() == null) {
            throw new RateLimiterConfigurationException("user-rate-limiter.type 不能为空");
        }

        Map<String, RateLimiterRuleProperties> rules = properties.getRules();
        if (rules == null || rules.isEmpty()) {
            throw new RateLimiterConfigurationException("user-rate-limiter.rules 至少要配置一条规则");
        }

        rules.forEach(this::validateRule);

        if (properties.getType() == RateLimiterType.REDIS) {
            validateRedis(properties.getRedis());
        }
    }

    private void validateRule(String ruleName, RateLimiterRuleProperties rule) {

        if (ruleName == null || !RULE_NAME_PATTERN.matcher(ruleName).matches()) {
            throw new RateLimiterConfigurationException(
                    "非法规则 ID: " + ruleName + "，必须匹配 " + RULE_NAME_PATTERN.pattern()
            );
        }

        if (rule == null) {
            throw new RateLimiterConfigurationException("规则 " + ruleName + " 的配置不能为空");
        }

        if (rule.getWindowSizeSeconds() != null
                && rule.getWindowSizeSeconds() > RateLimiterConstants.MAX_WINDOW_SECONDS) {
            throw new RateLimiterConfigurationException(
                    "规则 " + ruleName + " 的 windowSizeSeconds 不能超过 "
                            + RateLimiterConstants.MAX_WINDOW_SECONDS + " 秒"
            );
        }

        if (rule.getLockSizeSeconds() != null
                && rule.getLockSizeSeconds() > RateLimiterConstants.MAX_LOCK_SECONDS) {
            throw new RateLimiterConfigurationException(
                    "规则 " + ruleName + " 的 lockSizeSeconds 不能超过 "
                            + RateLimiterConstants.MAX_LOCK_SECONDS + " 秒"
            );
        }

        /*
         * idleTimeoutSeconds 必须在这里拦下：LocalUserRateLimiter 内部还有一层
         * MAX_TIME_SECONDS 的换算保护，若配置超限只会在创建限流器（容器刷新
         * 后期）时抛出 IllegalArgumentException。提前到配置校验，失败原因更明确。
         */
        if (rule.getIdleTimeoutSeconds() != null
                && rule.getIdleTimeoutSeconds() > RateLimiterConstants.MAX_TIME_SECONDS) {
            throw new RateLimiterConfigurationException(
                    "规则 " + ruleName + " 的 idleTimeoutSeconds 不能超过 "
                            + RateLimiterConstants.MAX_TIME_SECONDS + " 秒"
            );
        }

        /*
         * 回收条件是“空闲超时 + 队列全部过期”，因此 idleTimeout 小于窗口时
         * 窗口不会提前回收。这里只告警，不拒绝启动。
         */
        if (rule.getWindowSizeSeconds() != null
                && rule.getIdleTimeoutSeconds() != null
                && rule.getIdleTimeoutSeconds() < rule.getWindowSizeSeconds()) {
            log.warn("规则 {} 的 idleTimeoutSeconds({}) 小于 windowSizeSeconds({})，"
                            + "UserWindow 仍需等待窗口内记录过期后才能回收，实际回收时间可能超过 idleTimeoutSeconds",
                    ruleName,
                    rule.getIdleTimeoutSeconds(),
                    rule.getWindowSizeSeconds());
        }
    }

    private void validateRedis(RedisProperties redis) {

        if (redis == null) {
            throw new RateLimiterConfigurationException("type=REDIS 时 user-rate-limiter.redis 不能为空");
        }

        String keyPrefix = redis.getKeyPrefix();
        if (keyPrefix == null || !KEY_PREFIX_PATTERN.matcher(keyPrefix).matches()) {
            throw new RateLimiterConfigurationException(
                    "redis.key-prefix 非法: " + keyPrefix + "，只允许字母、数字和 . _ : -"
            );
        }

        if (redis.getFallbackStrategy() == null) {
            throw new RateLimiterConfigurationException("redis.fallback-strategy 不能为空");
        }

        SubjectKeyProperties subjectKey = redis.getSubjectKey();
        if (subjectKey == null) {
            throw new RateLimiterConfigurationException("redis.subject-key 不能为空");
        }

        if (!SUPPORTED_ALGORITHM.equals(subjectKey.getAlgorithm())) {
            throw new RateLimiterConfigurationException(
                    "redis.subject-key.algorithm 第一版只支持 " + SUPPORTED_ALGORITHM
            );
        }

        String secret = subjectKey.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new RateLimiterConfigurationException(
                    "type=REDIS 时必须配置 redis.subject-key.secret"
            );
        }

        int secretBytes = secret.getBytes(StandardCharsets.UTF_8).length;
        if (secretBytes < MIN_SECRET_BYTES) {
            throw new RateLimiterConfigurationException(
                    "redis.subject-key.secret 至少需要 " + MIN_SECRET_BYTES + " 字节，当前为 " + secretBytes + " 字节"
            );
        }

        if (DEV_DEFAULT_SECRET.equals(secret)) {
            log.warn("redis.subject-key.secret 正在使用公开的开发默认密钥，"
                    + "生产环境必须通过环境变量 RATE_LIMIT_HMAC_SECRET 注入随机密钥，否则 Redis Key 可被构造");
        }
    }
}
