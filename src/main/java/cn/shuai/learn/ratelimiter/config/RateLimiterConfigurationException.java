package cn.shuai.learn.ratelimiter.config;

/**
 * 限流配置校验失败时抛出，用于在启动阶段快速失败。
 */
public class RateLimiterConfigurationException extends RuntimeException {

    public RateLimiterConfigurationException(String message) {
        super(message);
    }

    public RateLimiterConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
