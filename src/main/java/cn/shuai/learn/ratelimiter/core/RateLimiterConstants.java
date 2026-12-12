package cn.shuai.learn.ratelimiter.core;

/**
 * 限流组件的公共常量。
 * <p>
 * 集中放置时间上限，避免同一约束散落在配置校验和各个实现类中。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public final class RateLimiterConstants {

    /**
     * 滑动窗口上限：7 天。
     */
    public static final long MAX_WINDOW_SECONDS = 7L * 24 * 60 * 60;

    /**
     * 锁定时长上限：7 天。
     */
    public static final long MAX_LOCK_SECONDS = 7L * 24 * 60 * 60;

    private RateLimiterConstants() {
    }
}
