package cn.shuai.learn.ratelimiter.local;

import cn.shuai.learn.ratelimiter.core.RateLimitResult;
import cn.shuai.learn.ratelimiter.core.RejectReason;
import cn.shuai.learn.ratelimiter.core.SubjectKey;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * LOCAL 限流器测试：算法语义、窗口边界、锁定、回收、并发。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class LocalUserRateLimiterTest {

    private static final SubjectKey USER = SubjectKey.user(10001L);

    @Test
    void shouldAllowExactlyMaxRequestsThenReject() {
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(5, 60, 900, 1800);

        for (int i = 1; i <= 5; i++) {
            assertTrue(limiter.acquire(USER).isAllowed(), "第 " + i + " 次请求应放行");
        }

        RateLimitResult sixth = limiter.acquire(USER);
        assertFalse(sixth.isAllowed());
        assertEquals(RejectReason.RATE_LIMITED, sixth.getRejectReason());
        assertTrue(sixth.getRetryAfterMillis() > 0);
    }

    @Test
    void shouldRejectDuringLockAndRecheckAfterLockExpires() {
        AtomicLong now = new AtomicLong(0L);
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(2, 60, 10, 1800, now::get);

        assertTrue(limiter.acquire(USER).isAllowed());
        assertTrue(limiter.acquire(USER).isAllowed());
        assertFalse(limiter.acquire(USER).isAllowed(), "第 3 次触发锁定");

        now.set(TimeUnit.SECONDS.toNanos(5));
        assertFalse(limiter.acquire(USER).isAllowed(), "锁定期内拒绝");

        // 锁定结束后，窗口内 2 条旧记录（t=0）超出 60s 窗口，应恢复放行
        now.set(TimeUnit.SECONDS.toNanos(71));
        assertTrue(limiter.acquire(USER).isAllowed(), "锁定结束且旧记录过期后放行");
    }

    @Test
    void shouldKeepRequestExactlyOnWindowLeftBoundary() {
        AtomicLong now = new AtomicLong(0L);
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(2, 60, 0, 1800, now::get);

        assertTrue(limiter.acquire(USER).isAllowed());
        now.set(TimeUnit.SECONDS.toNanos(60));
        // 第一条恰好位于 [now-60, now] 左边界，仍计入，本次为第 2 次请求，放行
        assertTrue(limiter.acquire(USER).isAllowed());
        // 若边界记录被误清理，本次将放行；被拒绝证明边界记录确实计入
        assertFalse(limiter.acquire(USER).isAllowed());
    }

    @Test
    void shouldNotRecordRejectedRequests() {
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(2, 60, 0, 1800);

        assertTrue(limiter.acquire(USER).isAllowed());
        assertTrue(limiter.acquire(USER).isAllowed());
        for (int i = 0; i < 5; i++) {
            assertFalse(limiter.acquire(USER).isAllowed());
        }
        assertEquals(1, limiter.getUserWindowCount(), "只有 1 个主体窗口");
    }

    @Test
    void shouldIsolateDifferentSubjects() {
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(1, 60, 0, 1800);

        assertTrue(limiter.acquire(SubjectKey.user(1L)).isAllowed());
        assertTrue(limiter.acquire(SubjectKey.user(2L)).isAllowed());
        assertTrue(limiter.acquire(SubjectKey.device("dev-001")).isAllowed());
        assertFalse(limiter.acquire(SubjectKey.user(1L)).isAllowed());
        assertEquals(3, limiter.getUserWindowCount());
    }

    @Test
    void shouldAllowExactlyMaxUnderConcurrency() throws Exception {
        int threads = 32;
        int max = 10;
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(max, 3600, 0, 7200);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger passed = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    if (limiter.acquire(USER).isAllowed()) {
                        passed.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals(max, passed.get(), "并发下放行数必须严格等于 maxRequestsCount");
    }

    @Test
    void shouldRejectNullSubject() {
        LocalUserRateLimiter limiter = new LocalUserRateLimiter(5, 60, 0, 1800);
        assertThrows(IllegalArgumentException.class, () -> limiter.acquire(null));
    }
}
