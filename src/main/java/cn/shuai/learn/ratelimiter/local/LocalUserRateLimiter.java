package cn.shuai.learn.ratelimiter.local;

import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RateLimiter;
import cn.shuai.learn.ratelimiter.core.RateLimiterConstants;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import cn.shuai.learn.ratelimiter.core.SubjectKey;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 本地用户级滑动日志限流器。
 * <p>
 * 每个主体拥有独立窗口，用最近 windowSize 内的请求时间戳精确计数；
 * 达到阈值即拒绝当前请求，并按配置进入锁定。空闲窗口由请求线程惰性回收，
 * 无需额外的调度线程。
 * <p>
 * 并发约定：
 * <ul>
 *     <li>ConcurrentHashMap 只保证 Map 操作的安全，窗口内部状态由窗口对象自身锁保护；</li>
 *     <li>请求处理与窗口回收必须争用同一把锁（窗口对象本身）；</li>
 *     <li>全量回收由 AtomicLong + CAS 抢占执行权，同一时刻只有一个线程扫描。</li>
 * </ul>
 * <p>
 * 注意：这是单 JVM 本地限流器，多实例部署时各实例的限流状态相互独立。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class LocalUserRateLimiter implements RateLimiter {

    /**
     * 两次全量回收的最小间隔，避免持续请求时每次都做全量扫描。
     */
    private static final long CLEAN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);

    /**
     * 触发全量回收的最小窗口数量。
     * <p>
     * 纯粹的性能阈值：窗口规模较小时不值得承担扫描成本。代价是窗口数
     * 长期低于该值时不会自动回收。
     */
    private static final int CLEAN_MIN_SIZE = 128;

    /**
     * 时间参数上限：365 天。
     * <p>
     * 直接引用配置校验使用的同一个常量，避免校验与实现各自维护一套上限，
     * 出现"校验通过但创建时失败"的落差。
     */
    private static final long MAX_TIME_SECONDS = RateLimiterConstants.MAX_TIME_SECONDS;

    /**
     * 窗口内最大请求限制数量。
     */
    private final long maxRequestsCount;

    /**
     * 滑动窗口长度，单位：纳秒。
     */
    private final long windowSizeNanos;

    /**
     * 触发限流后的锁定时长，单位：纳秒；0 表示不额外锁定。
     */
    private final long lockSizeNanos;

    /**
     * 锁定时长，单位：毫秒，用于向调用方返回建议重试时间。
     */
    private final long lockSizeMillis;

    /**
     * 窗口空闲回收阈值，单位：纳秒。
     * <p>
     * 该值不等同于窗口长度，它表示窗口对象在 Map 中的保留时长。
     */
    private final long idleTimeoutNanos;

    private final ConcurrentMap<String, UserWindow> userWindows = new ConcurrentHashMap<>();

    /**
     * 上一次启动全量回收的时间。
     * <p>
     * 读取与更新是复合操作，CAS 可保证一轮清理只有一个线程启动。
     */
    private final AtomicLong lastCleanNanos;

    /**
     * 时间源，生产环境为 {@link System#nanoTime()}，测试可注入可控时钟。
     */
    private final LongSupplier nanoClock;

    public LocalUserRateLimiter(long maxRequestsCount,
                                long windowSizeSeconds,
                                long lockSizeSeconds,
                                long idleTimeoutSeconds) {
        this(maxRequestsCount, windowSizeSeconds, lockSizeSeconds, idleTimeoutSeconds, System::nanoTime);
    }

    /**
     * 允许注入时间源的构造器，供单元测试模拟窗口与锁定的时间推进。
     */
    LocalUserRateLimiter(long maxRequestsCount,
                         long windowSizeSeconds,
                         long lockSizeSeconds,
                         long idleTimeoutSeconds,
                         LongSupplier nanoClock) {

        if (maxRequestsCount <= 0) {
            throw new IllegalArgumentException("maxRequestsCount 必须大于 0");
        }
        if (windowSizeSeconds <= 0) {
            throw new IllegalArgumentException("windowSizeSeconds 必须大于 0");
        }
        if (lockSizeSeconds < 0) {
            throw new IllegalArgumentException("lockSizeSeconds 不能小于 0");
        }
        if (idleTimeoutSeconds <= 0) {
            throw new IllegalArgumentException("idleTimeoutSeconds 必须大于 0");
        }

        this.maxRequestsCount = maxRequestsCount;
        this.windowSizeNanos = secondsToNanos(windowSizeSeconds);
        this.lockSizeNanos = secondsToNanos(lockSizeSeconds);
        this.lockSizeMillis = TimeUnit.SECONDS.toMillis(lockSizeSeconds);
        this.idleTimeoutNanos = secondsToNanos(idleTimeoutSeconds);
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.lastCleanNanos = new AtomicLong(nanoTime());
    }

    @Override
    public RateLimitResult acquire(SubjectKey subjectKey) {

        if (subjectKey == null) {
            throw new IllegalArgumentException("subjectKey 不能为空");
        }

        String limitKey = subjectKey.getValue();

        // 惰性回收：窗口数达到阈值且超过回收间隔时才全量扫描，
        // 扫描在当前请求线程中执行，可能增加本次请求的延迟。
        maybeCleanStaleWindows();

        while (true) {

            // computeIfAbsent 保证同一 Key 的创建是安全的。
            UserWindow userWindow = userWindows.computeIfAbsent(limitKey, key -> new UserWindow(nanoTime()));

            // 同一用户串行处理；不同用户持有不同窗口对象，仍可并发。
            synchronized (userWindow) {

                /*
                 * 校验窗口对象是否仍是 Map 中的当前映射。
                 *
                 * 窗口可能在进入锁之前被回收线程移除，同时其他请求已为同一
                 * limitKey 创建了新窗口。若不校验，旧窗口会继续参与限流，
                 * 同一用户就会存在两份独立状态，导致限流失效。
                 */
                if (userWindows.get(limitKey) != userWindow) {
                    continue;
                }

                // 在锁内取时间，使时间戳顺序与同一用户的实际处理顺序一致。
                long now = nanoTime();
                userWindow.lastAccessNanos = now;

                /*
                 * 第一步：检查锁定状态。
                 *
                 * 必须先判锁定再清理队列，否则队列为空时可能绕过锁定。
                 */
                if (userWindow.lockedUntilNanos != 0L && now - userWindow.lockedUntilNanos < 0) {
                    return RateLimitResult.reject(
                            RejectReason.RATE_LIMITED,
                            toMillisCeil(userWindow.lockedUntilNanos - now)
                    );
                }

                /*
                 * 第二步：清理过期记录，统计区间为 [now - windowSize, now]。
                 *
                 * 队列按时间有序，只需从队头删除 time < windowStart 的记录；
                 * 队头未过期时后续记录必然也未过期。
                 */
                cleanStaleRequests(userWindow, now);

                /*
                 * 第三步：判断是否达到阈值。
                 *
                 * 前 maxRequestsCount 次请求通过，第 maxRequestsCount + 1 次
                 * 触发限流，被拒请求不进入队列。
                 */
                if (userWindow.requests.size() >= maxRequestsCount) {

                    /*
                     * 第四步：触发锁定。
                     *
                     * lockSizeNanos 为 0 时不设置截止时间，仅依赖滑动窗口。
                     * now + lockSizeNanos 允许 nanoTime 自然回绕，到期与否统一用差值判断。
                     */
                    if (lockSizeNanos > 0) {
                        userWindow.lockedUntilNanos = now + lockSizeNanos;
                    }

                    return RateLimitResult.reject(
                            RejectReason.RATE_LIMITED,
                            retryAfterReject(userWindow, now)
                    );
                }

                // 第五步：请求通过，时间戳入队，供后续请求清理与计数。
                userWindow.requests.offerLast(now);
                return RateLimitResult.allow();
            }
        }
    }

    /**
     * 计算拒绝后的建议重试时间。
     * <p>
     * 已触发锁定则直接返回锁定时长；未锁定（lockSize=0）则返回窗口内
     * 最早一条请求移出窗口所需的时间。
     */
    private long retryAfterReject(UserWindow userWindow, long now) {
        if (lockSizeNanos > 0) {
            return lockSizeMillis;
        }

        Long oldest = userWindow.requests.peekFirst();
        if (oldest == null) {
            return 0L;
        }

        return Math.max(1L, toMillisCeil(oldest + windowSizeNanos - now));
    }

    /**
     * 惰性回收入口。
     * <p>
     * 借请求线程执行扫描，不额外创建定时任务线程；通过 CAS 保证同一时刻
     * 只有一个线程扫描，且回收过程不会破坏正在使用的窗口。
     */
    private void maybeCleanStaleWindows() {

        if (userWindows.size() < CLEAN_MIN_SIZE) {
            return;
        }

        long now = nanoTime();

        while (true) {

            long lastClean = lastCleanNanos.get();

            if (now - lastClean < CLEAN_INTERVAL_NANOS) {
                return;
            }

            // 抢占本轮执行权：CAS 成功者扫描，失败者重读时间后通常直接返回。
            if (lastCleanNanos.compareAndSet(lastClean, now)) {
                break;
            }
        }

        /*
         * ConcurrentHashMap 的迭代器是弱一致的：无需锁全表，可与增删并发，
         * 但不保证遍历到某一时刻的完整快照。漏扫的窗口留待下一轮即可。
         */
        for (Map.Entry<String, UserWindow> entry : userWindows.entrySet()) {
            cleanOneWindow(entry.getKey(), entry.getValue());
        }
    }

    /**
     * 尝试回收单个用户窗口。
     */
    private void cleanOneWindow(String limitKey, UserWindow userWindow) {

        /*
         * 必须与 acquire() 争用同一把锁（窗口对象本身），才能避免并发
         * 操作 ArrayDeque 或 lastAccessNanos，也避免删除正在做限流判断的窗口。
         */
        synchronized (userWindow) {

            // 对象已被移除或替换时，无需回收。
            if (userWindows.get(limitKey) != userWindow) {
                return;
            }

            long now = nanoTime();

            // 仍处于活跃访问期，暂不回收。
            if (now - userWindow.lastAccessNanos < idleTimeoutNanos) {
                return;
            }

            /*
             * 锁定期内不能删除窗口，否则下次请求会重建一个没有锁定
             * 状态的窗口，等于绕过锁定。
             */
            if (userWindow.lockedUntilNanos != 0L && now - userWindow.lockedUntilNanos < 0) {
                return;
            }

            cleanStaleRequests(userWindow, now);

            // 仍有未过期请求，说明窗口状态仍有效，保留。
            if (!userWindow.requests.isEmpty()) {
                return;
            }

            /*
             * 用条件删除 remove(key, value)，仅当映射仍指向当前对象时才移除，
             * 避免误删其他线程刚创建的新窗口。
             */
            userWindows.remove(limitKey, userWindow);
        }
    }

    /**
     * 清理窗口外记录，保留区间 [now - windowSize, now]。
     */
    private void cleanStaleRequests(UserWindow userWindow, long now) {

        long windowStart = now - windowSizeNanos;

        while (!userWindow.requests.isEmpty()) {

            Long oldestTimestamp = userWindow.requests.peekFirst();
            if (oldestTimestamp == null) {
                break;
            }

            // 严格小于左边界才移除：恰好位于边界的请求仍然计数。
            if (oldestTimestamp - windowStart < 0) {
                userWindow.requests.pollFirst();
            } else {
                break;
            }
        }
    }

    private long nanoTime() {
        return nanoClock.getAsLong();
    }

    /**
     * 纳秒转毫秒，向上取整，避免返回 0 让调用方立刻重试。
     */
    private static long toMillisCeil(long nanos) {
        if (nanos <= 0) {
            return 0L;
        }
        return (nanos + 999_999L) / 1_000_000L;
    }

    /**
     * 将秒转换为纳秒，并限制上界以防溢出影响时间差比较。
     */
    private static long secondsToNanos(long seconds) {
        if (seconds > MAX_TIME_SECONDS) {
            throw new IllegalArgumentException("时间参数过大，不能超过 " + MAX_TIME_SECONDS + " 秒");
        }
        return TimeUnit.SECONDS.toNanos(seconds);
    }

    /**
     * 当前窗口数量，主要用于测试与监控。
     * <p>
     * ConcurrentHashMap.size() 是估算值，并发修改期间不应视为严格快照。
     */
    public int getUserWindowCount() {
        return userWindows.size();
    }

    /**
     * 单个主体的滑动窗口状态。
     * <p>
     * 所有字段只在 {@code synchronized(this)} 内访问。
     */
    private static final class UserWindow {

        /**
         * 请求时间戳队列，按请求先后顺序排列。
         * <p>
         * 同用户操作已由锁串行化，队列无需自带并发安全，且 size() 为 O(1)、
         * 无需为每个元素分配链表节点。
         */
        private final Deque<Long> requests = new ArrayDeque<>();

        /**
         * 锁定截止时间，0 表示未锁定。
         */
        private long lockedUntilNanos;

        /**
         * 最后一次访问时间，回收线程据此判断用户是否长期空闲。
         */
        private long lastAccessNanos;

        private UserWindow(long now) {
            this.lastAccessNanos = now;
        }
    }
}
