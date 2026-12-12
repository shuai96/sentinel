package cn.shuai.learn.ratelimiter.core;

/**
 * 统一限流接口。
 * <p>
 * 职责只有一件事：根据主体执行限流并返回结果。
 * 不负责日志、监控、降级、Bean 注册和 Listener 调用。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public interface RateLimiter {

    /**
     * 尝试为指定主体获取一次请求许可。
     *
     * @param subjectKey 限流主体，不能为空
     * @return 限流结果，不会为 null
     */
    RateLimitResult acquire(SubjectKey subjectKey);
}
