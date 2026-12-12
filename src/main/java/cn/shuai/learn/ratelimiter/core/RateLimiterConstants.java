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

    /**
     * 时间参数换算上限：365 天。
     * <p>
     * 该值只保证秒转纳秒不溢出，并不是业务语义上的"合理时长"。窗口与锁定
     * 另有更严格的 7 天上限（{@link #MAX_WINDOW_SECONDS}、{@link #MAX_LOCK_SECONDS}）。
     * <p>
     * idleTimeoutSeconds 没有单独的业务上限，但同样必须受此约束：超过该值的
     * 配置无法完成纳秒换算，若只在创建限流器时才发现，会出现"启动校验通过、
     * 运行期才抛异常"的情况。配置校验必须使用同一个常量，不能各写一套。
     */
    public static final long MAX_TIME_SECONDS = 365L * 24 * 60 * 60;

    private RateLimiterConstants() {
    }
}
