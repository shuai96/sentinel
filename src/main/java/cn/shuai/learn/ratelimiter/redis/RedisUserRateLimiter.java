package cn.shuai.learn.ratelimiter.redis;

import cn.shuai.learn.ratelimiter.config.RateLimiterRuleProperties;
import cn.shuai.learn.ratelimiter.core.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Redis 分布式滑动日志限流器。
 * <p>
 * 使用 ZSET 记录请求：Score 为 Redis TIME 产生的微秒时间戳，Member 为 UUID；
 * 锁定状态单独使用一个带 TTL 的 Key。请求 Key 与锁定 Key 使用相同的
 * {@code {subject:digest}} Hash Tag，保证在 Redis Cluster 中落在同一个 Slot，
 * 从而可以在一个 Lua 脚本内原子操作。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RedisUserRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisUserRateLimiter.class);

    /**
     * 请求 Key 的 TTL 安全余量。
     */
    private static final long TTL_SAFETY_MILLIS = 60_000L;

    /**
     * 脚本结果码：正常放行。
     */
    private static final long RESULT_ALLOWED = 0L;

    /**
     * 脚本结果码：处于锁定状态。
     */
    private static final long RESULT_LOCKED = 1L;

    /**
     * 脚本结果码：窗口内请求数达到阈值。
     */
    private static final long RESULT_THRESHOLD = 2L;

    /**
     * 脚本结果码：锁定 Key 缺少 TTL，脚本已补写。属于异常状态，需要告警，
     * 不能静默当成普通拒绝。
     */
    private static final long RESULT_LOCK_TTL_REPAIRED = 3L;

    /**
     * 建议重试时间的下限，单位：毫秒。
     * <p>
     * 拒绝结果返回 0 会让调用方立即重试，在锁定或阈值触发时形成忙等；
     * 窗口边界处微秒换算毫秒向上取整后仍可能是 0，因此统一兜底为 1ms。
     */
    private static final long MIN_RETRY_AFTER_MILLIS = 1L;

    /**
     * 所有判断都在一次脚本执行中完成，避免 EXISTS/ZCARD/ZADD 之间的竞态。
     */
    private static final String LUA = """
            -- KEYS[1] requests key
            -- KEYS[2] lock key
            -- ARGV[1] max requests
            -- ARGV[2] window size, micros
            -- ARGV[3] lock size, millis
            -- ARGV[4] unique member
            -- ARGV[5] request key ttl, millis
            
            -- Redis 统一时间源，避免应用服务器时钟偏差
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
            
            local maxCount = tonumber(ARGV[1])
            local windowMicros = tonumber(ARGV[2])
            local lockMillis = tonumber(ARGV[3])
            
            -- 1. 先检查锁定状态
            if redis.call('EXISTS', KEYS[2]) == 1 then
                local ttl = redis.call('PTTL', KEYS[2])

                -- PTTL 返回 -1：Key 存在但没有过期时间。正常情况下锁定 Key 只由
                -- SET ... PX 创建，不会落入该状态；一旦出现（历史数据、人工写入、
                -- 脚本升级等），若按 0 处理会让请求被永久拒绝且 retryAfter 恒为 0。
                -- 这里按锁定时长补写 TTL 自愈，并用结果码 3 让上层记录告警。
                if ttl == -1 then
                    local repair = lockMillis
                    if repair <= 0 then
                        repair = 1
                    end
                    redis.call('PEXPIRE', KEYS[2], string.format('%.0f', repair))
                    return {0, repair, 3}
                end

                -- PTTL 返回 -2：Key 在 EXISTS 与 PTTL 之间恰好过期，属正常竞态，
                -- 视为未锁定，继续走下面的正常流程。
                if ttl >= 0 then
                    return {0, ttl, 1}
                end
            end
            
            -- 2. 清理窗口外记录，区间为 [now - window, now]
            local windowStart = now - windowMicros
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', '(' .. string.format('%.0f', windowStart))
            
            -- 3. 统计窗口内请求数量
            local count = redis.call('ZCARD', KEYS[1])
            
            -- 4. 达到阈值：按配置锁定并拒绝，本次请求不记录
            if count >= maxCount then
                local retry = 0
                if lockMillis > 0 then
                    redis.call('SET', KEYS[2], '1', 'PX', string.format('%.0f', lockMillis))
                    retry = lockMillis
                else
                    -- lockSize=0：只能按窗口边界给出建议重试时间。
                    -- Redis TIME 是微秒精度，换算成毫秒向上取整后仍可能得到 0；
                    -- 返回 0 会让调用方立即重试，形成无意义的忙等循环，因此下限固定 1ms。
                    local oldest = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                    if oldest[2] then
                        retry = math.ceil((tonumber(oldest[2]) + windowMicros - now) / 1000)
                    end
                    if retry < 1 then
                        retry = 1
                    end
                end
                return {0, retry, 2}
            end
            
            -- 5. 记录本次请求
            redis.call('ZADD', KEYS[1], string.format('%.0f', now), ARGV[4])
            redis.call('PEXPIRE', KEYS[1], string.format('%.0f', ARGV[5]))
            
            return {1, 0, 0}
            """;

    /**
     * 返回数组：[是否放行, 建议重试毫秒, 结果码]
     * 结果码：0 放行，1 锁定中，2 达到阈值，3 锁定 Key 缺少 TTL 已补写。
     * {@code allowed} 与结果码必须双向一致，见 {@link #toResult(List)}。
     */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ACQUIRE_SCRIPT = new DefaultRedisScript<>(LUA, List.class);

    private final String ruleName;

    private final String keyPrefix;

    private final int maxRequestsCount;

    private final long windowSizeMicros;

    private final long lockSizeMillis;

    private final long requestKeyTtlMillis;

    private final StringRedisTemplate redisTemplate;

    private final SubjectKeyEncoder subjectKeyEncoder;

    public RedisUserRateLimiter(String ruleName,
                                RateLimiterRuleProperties rule,
                                String keyPrefix,
                                StringRedisTemplate redisTemplate,
                                SubjectKeyEncoder subjectKeyEncoder) {

        this.ruleName = ruleName;
        this.keyPrefix = keyPrefix;
        this.redisTemplate = redisTemplate;
        this.subjectKeyEncoder = subjectKeyEncoder;
        this.maxRequestsCount = rule.getMaxRequestsCount();
        this.windowSizeMicros = rule.getWindowSizeSeconds() * 1_000_000L;
        this.lockSizeMillis = rule.getLockSizeSeconds() * 1000L;
        this.requestKeyTtlMillis = calculateRequestKeyTtl(
                rule.getWindowSizeSeconds() * 1000L,
                this.lockSizeMillis
        );
    }

    @Override
    public RateLimitResult acquire(SubjectKey subjectKey) {

        if (subjectKey == null) {
            throw new IllegalArgumentException("subjectKey 不能为空");
        }

        String digest = subjectKeyEncoder.encode(subjectKey);
        String subjectTag = "{" + "subject:" + digest + "}";
        String baseKey = keyPrefix + ":" + ruleName + ":" + subjectTag;

        List<String> keys = List.of(baseKey + ":requests", baseKey + ":lock");

        List<?> reply;
        try {
            reply = redisTemplate.execute(
                    ACQUIRE_SCRIPT,
                    keys,
                    String.valueOf(maxRequestsCount),
                    String.valueOf(windowSizeMicros),
                    String.valueOf(lockSizeMillis),
                    UUID.randomUUID().toString(),
                    String.valueOf(requestKeyTtlMillis)
            );
        } catch (RuntimeException e) {
            throw translate(e);
        }

        return toResult(reply);
    }

    /**
     * 请求 Key 至少覆盖窗口长度，并额外保留锁定期间的计数，最后加安全余量。
     * 锁定 Key 有独立 TTL，不依赖请求 Key 的过期时间。
     */
    private static long calculateRequestKeyTtl(long windowMillis, long lockMillis) {
        return windowMillis + Math.max(lockMillis, windowMillis) + TTL_SAFETY_MILLIS;
    }

    /**
     * 解析 Lua 脚本返回值 {@code [是否放行, 建议重试毫秒, 结果码]}。
     * <p>
     * 两个字段必须双向一致：{@code allowed=1} 只能搭配结果码 0，{@code allowed=0}
     * 只能搭配结果码 1/2/3。只校验其中一个方向是不够的——脚本被误改后若返回
     * {@code {1, 0, 2}}（要求拒绝却标记放行），单边校验会静默放行，直接突破限流。
     * <p>
     * 未知结果码与矛盾组合一律归为基础设施异常，交由降级策略处理，
     * 不能当成"普通限流拒绝"掩盖协议错位。
     * <p>
     * 包级可见，便于直接构造返回值验证协议解析，无需真实 Redis。
     */
    RateLimitResult toResult(List<?> reply) {

        if (reply == null || reply.size() < 3) {
            throw new RateLimitInfrastructureException("Redis 限流脚本返回结果格式非法: " + reply, null);
        }

        long allowed;
        long retryAfterMillis;
        long resultCode;

        try {
            allowed = asLong(reply.get(0));
            retryAfterMillis = asLong(reply.get(1));
            resultCode = asLong(reply.get(2));
        } catch (RuntimeException e) {
            throw new RateLimitInfrastructureException("Redis 限流脚本返回值无法解析: " + reply, e);
        }

        if (allowed != 0L && allowed != 1L) {
            throw new RateLimitInfrastructureException(
                    "Redis 限流脚本返回非法 allowed 标志: " + allowed, null
            );
        }

        if (allowed == 1L) {
            // 放行时结果码必须为 0，否则说明脚本与解析侧协议已错位。
            if (resultCode != RESULT_ALLOWED) {
                throw new RateLimitInfrastructureException(
                        "Redis 限流脚本返回矛盾结果：allowed=1，但结果码为 " + resultCode, null
                );
            }
            return RateLimitResult.allow();
        }

        // 拒绝时重试时间至少 1ms，避免调用方立即重试。
        long retry = Math.max(MIN_RETRY_AFTER_MILLIS, retryAfterMillis);

        if (resultCode == RESULT_LOCKED || resultCode == RESULT_THRESHOLD) {
            return RateLimitResult.reject(RejectReason.RATE_LIMITED, retry);
        }

        if (resultCode == RESULT_LOCK_TTL_REPAIRED) {
            // 脚本已经补写 TTL，本次仍按锁定拒绝，同时通过日志暴露异常状态。
            log.warn("检测到锁定 Key 缺少过期时间，已按锁定时长补写，rule={}", ruleName);
            return RateLimitResult.reject(RejectReason.RATE_LIMITED, retry);
        }

        if (resultCode == RESULT_ALLOWED) {
            throw new RateLimitInfrastructureException(
                    "Redis 限流脚本返回矛盾结果：allowed=0，但结果码表示放行", null
            );
        }

        throw new RateLimitInfrastructureException(
                "Redis 限流脚本返回未知结果码: " + resultCode, null
        );
    }

    /**
     * Lua 的数值返回在 Lettuce 下是 Long；兼容使用其他序列化器时返回的
     * String / byte[] 形态。
     */
    private static long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof byte[] bytes) {
            return Long.parseLong(new String(bytes, StandardCharsets.UTF_8));
        }
        if (value instanceof String text) {
            return Long.parseLong(text);
        }
        throw new IllegalStateException("无法解析 Redis 脚本返回值: " + value);
    }

    /**
     * 把 Redis 基础设施异常转换为统一异常，其余异常原样返回。
     * <p>
     * 不能把所有 RedisSystemException 都当作基础设施故障，必须分析根因：
     * 参数错误、类型错误、序列化错误都不应触发降级。
     */
    private static RuntimeException translate(RuntimeException error) {

        if (error instanceof RateLimitInfrastructureException) {
            return error;
        }

        if (isInfrastructureFailure(error)) {
            return new RateLimitInfrastructureException(
                    "Redis 限流命令执行失败: " + error.getMessage(),
                    error
            );
        }

        return error;
    }

    private static boolean isInfrastructureFailure(Throwable error) {

        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 10; depth++) {

            if (cause instanceof RedisConnectionFailureException
                    || cause instanceof QueryTimeoutException) {
                return true;
            }

            String className = cause.getClass().getName();
            if (className.equals("org.springframework.data.redis.RedisCommandTimeoutException")
                    || className.equals("io.lettuce.core.RedisConnectionException")
                    || className.equals("io.lettuce.core.RedisCommandTimeoutException")) {
                return true;
            }

            if (cause instanceof java.io.IOException
                    || cause instanceof java.util.concurrent.TimeoutException) {
                return true;
            }

            cause = cause.getCause();
        }

        return false;
    }
}
