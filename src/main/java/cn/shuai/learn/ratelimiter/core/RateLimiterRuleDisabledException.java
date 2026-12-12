package cn.shuai.learn.ratelimiter.core;

/**
 * 规则已被逻辑停用时抛出。
 * <p>
 * 第一版不支持物理删除 Spring Bean，停用后 Bean 保留到应用重启，
 * 后续调用统一抛出该异常。
 */
public class RateLimiterRuleDisabledException extends RuntimeException {

    private final String ruleName;

    public RateLimiterRuleDisabledException(String ruleName) {
        super("限流规则已停用: " + ruleName);
        this.ruleName = ruleName;
    }

    public String getRuleName() {
        return ruleName;
    }
}
