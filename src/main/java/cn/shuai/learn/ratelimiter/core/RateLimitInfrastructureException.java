package cn.shuai.learn.ratelimiter.core;

/**
 * 限流基础设施异常。
 * <p>
 * 只有 Redis 适配层确认的“基础设施故障”（连接失败、命令超时、服务不可用）
 * 才会被包装成该异常，并且只有该异常会触发降级。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimitInfrastructureException extends RuntimeException {

    public RateLimitInfrastructureException(String message, Throwable cause) {
        super(message, cause);
    }
}
