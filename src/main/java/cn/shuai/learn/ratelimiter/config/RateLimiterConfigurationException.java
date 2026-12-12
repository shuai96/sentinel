package cn.shuai.learn.ratelimiter.config;

/**
 * 限流配置校验失败时抛出，用于在启动阶段快速失败。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterConfigurationException extends RuntimeException {

    public RateLimiterConfigurationException(String message) {
        super(message);
    }

    public RateLimiterConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
