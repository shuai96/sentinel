# 从 Sentinel 学滑动窗口：原理剖析与自研组件实践

> 作者：shuai96（shuai96@126.com）　|　日期：2026-12-13　|　版本：1.0
>
> 配套代码：https://github.com/shuai96/sentinel

---

## 写在前面：这是一篇学习记录

限流是高并发系统里绕不开的话题，而滑动窗口是限流里最经典、也最容易被讲错的一类算法。

阿里巴巴 Sentinel 把滑动窗口做到了极致——`LeapArray` 那套定长环形数组 + 无锁快路径的设计，是教科书级的工程实现。我把它的源码啃了一遍，收获很大。同时，我也按自己的理解实现了一套限流组件，用的却是另一条路线——滑动日志。

所以这篇文章想做三件事：

1. **学习 Sentinel**：把它的滑动窗口实现原理讲清楚，作为标杆；
2. **落到实践**：讲讲我自己的组件为什么选了不同的路，以及滑动窗口系列算法在真实场景里怎么选型；
3. **后续计划**：把分桶滑动窗口也实现进组件，两种算法同台对比，用数据验证理论。

这不是"谁更好"的评测，而是一份**从源码学习到工程实践的完整笔记**。

---

## 一、滑动窗口算法家族

限流的本质是回答："在最近一段时间 T 内，这个主体来了多少次请求？"只要涉及"最近一段时间"，就绕不开时间窗口。窗口怎么切、怎么记、怎么算，决定了精度、内存和吞吐——三者不可兼得。

常见四条路线：

| 算法 | 核心思想 | 精度 | 空间 | 平滑度 |
| --- | --- | --- | --- | --- |
| 固定窗口 | 一个计数器，整点清零 | 差（临界 2 倍突刺） | O(1) | 差 |
| **滑动窗口（分桶）** | 大窗口切小桶，环形复用 | 近似（桶粒度误差） | O(桶数) | 中 |
| **滑动日志** | 存每条请求的时间戳 | **精确** | O(阈值 N) | 差 |
| 漏桶 / 令牌桶 | 控制流速而非总量 | 看实现 | O(1) | **好** |

本文聚焦中间两条——Sentinel 属于分桶滑动窗口，我的组件属于滑动日志。

### 先厘清一个常见混淆

"滑动窗口"和"滑动日志"常被当成一回事，其实差别很大：

- **滑动窗口（分桶式）**：把时间轴切成固定长度的**桶**，桶里只存一个**聚合计数**。窗口滑动时"整桶整桶"地进，读取时把有效期内的桶求和。
- **滑动日志**：把**每条请求的时间戳**都存下来，判定时删掉 `now - T` 之前的旧记录，数剩下的条数。窗口"逐条连续"滑动。

比喻一下：滑动窗口像**电表**——每个时间段读一次累计数，知道大概用了多少，不知道哪一秒开了空调；滑动日志像**流水账**——每一笔都记着确切时间，能精确回答过去任意区间发生了什么，但账本会随交易量变厚。

---

## 二、学习 Sentinel：LeapArray 环形分桶

Sentinel 的实时统计链路是：`StatisticSlot → StatisticNode → ArrayMetric → LeapArray → MetricBucket`。核心在 `LeapArray`。

### 2.1 数据结构

```java
public abstract class LeapArray<T> {
    protected int windowLengthInMs;   // 单个桶的长度
    protected int sampleCount;        // 桶的数量
    protected int intervalInMs;       // 总统计周期
    protected final AtomicReferenceArray<WindowWrap<T>> array; // 定长环形数组
}
```

构造时强制 `intervalInMs % sampleCount == 0`，于是 `windowLengthInMs = intervalInMs / sampleCount`。Sentinel 默认两套并行统计：

- 秒级：`interval=1000ms, sampleCount=2` → 每桶 **500ms**（QPS 用）
- 分钟级：`interval=60000ms, sampleCount=60` → 每桶 **1000ms**

**"环形"是关键**：数组下标由 `时间序号 % sampleCount` 决定，桶数量恒定，时间推进时同一个下标被后续时间片**重置复用**。内存与流量完全无关。

### 2.2 定位当前桶：四个分支

```java
public WindowWrap<T> currentWindow(long timeMillis) {
    int idx = calculateTimeIdx(timeMillis);              // 时间序号 % 数组长度
    long windowStart = calculateWindowStart(timeMillis); // 向下取整到桶边界
    while (true) {
        WindowWrap<T> old = array.get(idx);
        if (old == null) {
            // 分支1：CAS 创建，防止多线程重复建桶
            WindowWrap<T> w = new WindowWrap<>(windowLengthInMs, windowStart, newEmptyBucket(timeMillis));
            if (array.compareAndSet(idx, null, w)) return w;
            else Thread.yield();
        } else if (windowStart == old.windowStart()) {
            // 分支2：命中当前桶，无锁快路径（绝大多数请求走这里）
            return old;
        } else if (windowStart > old.windowStart()) {
            // 分支3：绕了一圈，旧桶过期 → tryLock 后重置复用
            if (updateLock.tryLock()) {
                try { return resetWindowTo(old, windowStart); }
                finally { updateLock.unlock(); }
            } else Thread.yield();
        } else {
            // 分支4：时间回退（时钟回拨），另建临时桶，不覆盖老数据
            return new WindowWrap<>(windowLengthInMs, windowStart, newEmptyBucket(timeMillis));
        }
    }
}
```

精髓在**分支 2**：命中当前桶直接返回、完全无锁，这是 Sentinel 高吞吐的根本。写入用 `LongAdder.add()`，把 CAS 竞争分摊到多个 cell。

### 2.3 读取：读时过滤过期桶

```java
public boolean isWindowDeprecated(long time, WindowWrap<T> w) {
    return time - w.windowStart() > intervalInMs;  // 时间差 > 周期即过期
}
```

**没有后台清理线程**：过期不是靠删除，而是读时按时间差过滤 + 新时间片覆盖复用。惰性淘汰，零维护成本。

### 2.4 精度：分桶的固有误差

分桶法有个绕不开的问题：**只能以桶为单位滑动**。把 1 分钟切成 6 个 10 秒桶、阈值 100，若以 20 次/秒从 0:05 开始打：

- 0:05–0:10 放进 100 次（第一个桶），之后被限流直到 1:00 窗口滑动
- 1:00–1:05 又放进 100 次（新桶）

于是 0:05–1:05 这个"滑动的一分钟"里实际进来了 **200 次**——阈值的 2 倍。桶越细误差越小，但不会归零。这是分桶法**用精度换空间与吞吐**的必然结果。

Sentinel 对此的态度很务实：把精度做成一个**旋钮**（`sampleCount`），越大越准、代价越高，让业务自己权衡。

### 2.5 从 Sentinel 学到的三个设计原则

1. **热路径无锁化**：90% 的请求只走"命中当前桶"这一条无锁快路径。
2. **内存恒定**：定长环形数组 + 复用，不随流量膨胀，抗打能力强。
3. **惰性回收**：过期靠读时过滤，不引入后台线程，避免额外调度复杂度。

这三点对我在自研组件里的设计影响很大——虽然数据结构不同，但"同主体串行/不同主体并行""惰性窗口回收""时间源鲁棒性"这些思路都能看到 Sentinel 的影子。

---

## 三、实践：自研组件的滑动日志实现

配套代码：**https://github.com/shuai96/sentinel**

这是一套 Spring Boot 4.2 限流 Starter（`rate-limiter-spring-boot-starter:1.0`），LOCAL 和 REDIS 双实现，业务侧统一面向 `RateLimitExecutor`。算法内核是滑动日志——**存每一条请求的时间戳**。

### 3.1 LOCAL：单 JVM 的滑动日志队列

每个主体一个 `ArrayDeque<Long>` 存时间戳，用窗口对象级 `synchronized` 实现"同主体串行、不同主体并行"（借鉴 Sentinel 的细粒度并发思想）：

```java
synchronized (userWindow) {
    // 1. 先判锁定（必须先判锁定再清理队列，否则队列为空时可能绕过锁定）
    if (userWindow.lockedUntilNanos != 0L && now - userWindow.lockedUntilNanos < 0) {
        return RateLimitResult.reject(RATE_LIMITED, toMillisCeil(...));
    }
    // 2. 清理窗口外记录，保留区间 [now - window, now]
    cleanStaleRequests(userWindow, now);
    // 3. 达到阈值？触发锁定并拒绝（被拒请求不入队）
    if (userWindow.requests.size() >= maxRequestsCount) {
        if (lockSizeNanos > 0) userWindow.lockedUntilNanos = now + lockSizeNanos;
        return RateLimitResult.reject(RATE_LIMITED, retryAfterReject(userWindow, now));
    }
    // 4. 放行，时间戳入队
    userWindow.requests.offerLast(now);
    return RateLimitResult.allow();
}
```

清理严格保留左边界 `[now-window, now]`：

```java
long windowStart = now - windowSizeNanos;
while (!userWindow.requests.isEmpty()) {
    long oldest = userWindow.requests.peekFirst();
    if (oldest - windowStart < 0) userWindow.requests.pollFirst(); // 严格小于左边界才删
    else break;
}
```

**时间源用 `System.nanoTime()`**（单调时钟），配合差值比较（`now - deadline < 0`）自然处理溢出回绕。这是从 Sentinel 的时间回退分支得到的启发：与其事后兜底，不如从源头选一个不会回拨的时钟。

### 3.2 REDIS：分布式的滑动日志

多实例场景把数据结构从内存队列换成 Redis ZSET——score 是请求时间戳（用 Redis `TIME` 的微秒），member 是 UUID。判断逻辑封装在单个 Lua 脚本里原子执行：

```lua
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000000 + tonumber(time[2])

-- 1. 检查锁定
if redis.call('EXISTS', KEYS[2]) == 1 then
    return {0, math.max(0, redis.call('PTTL', KEYS[2])), 1}
end
-- 2. 清理窗口外记录：[now - window, now]
local windowStart = now - windowMicros
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', '(' .. string.format('%.0f', windowStart))
-- 3. 统计窗口内请求数
local count = redis.call('ZCARD', KEYS[1])
-- 4. 达到阈值 → 锁定并拒绝
if count >= maxCount then
    if lockMillis > 0 then redis.call('SET', KEYS[2], '1', 'PX', lockMillis) end
    return {0, retry, 2}
end
-- 5. 放行并记录
redis.call('ZADD', KEYS[1], now, ARGV[4])
redis.call('PEXPIRE', KEYS[1], requestKeyTtl)
return {1, 0, 0}
```

几个实践细节：

- **时间源用 Redis `TIME`**，避免多机时钟偏差导致窗口错位——分布式下"谁的时间准"是首要问题。
- **Hash Tag `{subject:digest}`**：请求 Key 与锁定 Key 共享 tag，Cluster 下落到同一 Slot，保证脚本原子性。
- **主体 HMAC 摘要化**：Key 里是 HMAC-SHA256 摘要，手机号/IP 不落库。
- **故障降级**：仅基础设施异常触发，支持 `FAIL_OPEN / FAIL_CLOSED / LOCAL_FALLBACK` 三级策略。

### 3.3 为什么实践中选了滑动日志

Sentinel 的分桶法很优秀，但在我的场景里，滑动日志更合适：

- **阈值小**：短信 10 次/10 分钟、登录 5 次/分钟、注册 3 次/小时——存几十个时间戳成本可忽略。
- **要精确**：防刷、计费、风控类场景不能接受临界 2 倍突刺。
- **要原生分布式**：逐条记录在 Redis 里用 `ZADD + ZREMRANGEBYSCORE + ZCARD` 表达非常自然，比聚合桶更容易做原子化。

换句话说：**Sentinel 面向"通用中间件的最坏规模"，我的组件面向"具体业务的正确性"**。场景不同，选择不同。

---

## 四、两种思路对照

把学习和实践放在一起看，差异清清楚楚：

| 维度 | Sentinel 分桶滑动窗口 | 自研滑动日志 |
| --- | --- | --- |
| 统计模型 | 每桶一个聚合计数（LongAdder） | 每条请求一个时间戳（Deque / ZSET） |
| 精度 | 近似，桶边界最坏约 2 倍误差 | **精确**，任意区间严格 ≤ 阈值 |
| 空间 | O(桶数)，与流量无关 | O(阈值)，随流量增长 |
| 写入 | O(1) 无锁 | 入队 + 淘汰 / 一次 Lua |
| 判定 | O(桶数) 求和（2 或 60 次） | O(k) 淘汰队头 + O(1) 取 size |
| 并发 | CAS + 无锁读 + tryLock | 窗口对象级锁 / Lua 原子 |
| 时间源 | 墙钟 + 回退兜底 | 单调 nanoTime / Redis TIME |
| 分布式 | 需额外 Token Server | **双实现开箱即用** |
| 指标维度 | 多指标同桶（PASS/BLOCK/RT） | 单一计数为主 |

**从 Sentinel 借鉴的**：细粒度并发控制、惰性回收、时间源鲁棒性、低基数监控标签。
**实践中不同的**：用逐条时间戳换边界精确，用 Redis ZSET 换原生分布式能力。

---

## 五、选型心得

- **核心链路、超高 QPS、内存敏感** → Sentinel 的分桶法。它把精度做成旋钮，生态成熟，还有熔断、系统保护等一整套能力。
- **阈值小、主体明确、要求边界精确**（用户/手机号/IP 维度的防刷、计费） → 滑动日志。
- **想要流量平滑**（不只是控制总量，还要控制流速） → 两者都不够，该上漏桶或令牌桶。

一句话：**没有最好的算法，只有最匹配场景的取舍**。把 Sentinel 的源码读透，你就有了判断"什么时候该用什么"的底气。

---

## 六、后续计划：把滑动窗口也做进组件

目前组件里只有**滑动日志**一种算法实现。接下来的规划是在 **https://github.com/shuai96/sentinel** 这个项目中**补上一套滑动窗口（分桶式）限流实现**，让它和滑动日志在同一个组件里并存、可直接对比——这既是对组件的进一步完善，也是把从 Sentinel 学到的设计真正落到代码里。

### 要做的事

- **新增滑动窗口实现**：参照 `LeapArray` 的环形数组 + 分桶计数思路，实现 LOCAL 与 REDIS 两个版本，沿用组件现有的 `RateLimiter` 接口、配置体系和降级/监控能力。
- **算法可切换**：通过配置项（如 `algorithm: sliding-window | sliding-log`）在两种算法间切换，业务代码零改动，就像现在 `type: LOCAL / REDIS` 的切换一样。
- **同口径对比**：用相同的规则（阈值、窗口、主体维度）跑两种实现，把本文第四节的对照表从"理论推导"变成"实测结论"——重点验证精度误差、内存占用、吞吐差异，以及 Redis 下 ZSET 逐条记录与分桶计数在 Key 结构和原子性上的区别。
- **统一监控标签**：给指标加上 `algorithm` 维度，让两种算法的拒绝率、耗时可以在同一套 Micrometer 面板里直接对照。

### 为什么值得做

第四节的对照表目前来自源码分析和理论推导。只有当两种算法跑在同一个组件、同一套基准下，那些"近似 vs 精确""常数内存 vs 线性内存"的结论才有可度量的数字支撑。

做完后，组件就不再只有"精确但更贵"一条路，而是把选择权交给使用者：

- 阈值小、边界要精确 → **滑动日志**
- 高 QPS、内存敏感、能接受桶粒度近似 → **滑动窗口**

这也是对 Sentinel 最好的致敬：**读懂它的设计，再亲手实现一遍，用数据验证它的取舍**。

---

## 附录：配套代码与资料

- **GitHub 仓库**：https://github.com/shuai96/sentinel
- **Maven 坐标**：`cn.shuai.learn.sentinel:rate-limiter-spring-boot-starter:1.0`
- **LOCAL 滑动日志**：`src/main/java/cn/shuai/learn/ratelimiter/local/LocalUserRateLimiter.java`
- **REDIS 滑动日志 + Lua**：`src/main/java/cn/shuai/learn/ratelimiter/redis/RedisUserRateLimiter.java`
- **降级装饰器**：`src/main/java/cn/shuai/learn/ratelimiter/redis/RedisFallbackRateLimiter.java`
- **Micrometer 监控**：`src/main/java/cn/shuai/learn/ratelimiter/monitoring/MicrometerRateLimiterListener.java`
- **滑动窗口实现**：规划中，将在上述仓库补充，与滑动日志同组件对比（见第六节）

> 参考资料：Alibaba Sentinel 源码（LeapArray / ArrayMetric / MetricBucket）、阿里云开发者社区《Alibaba Sentinel 滑动窗口实现原理》、《单机和分布式场景下，有哪些流控方案？》
