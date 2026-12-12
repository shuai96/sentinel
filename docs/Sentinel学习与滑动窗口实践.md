# 从 Sentinel 的分桶统计到自研滑动日志：算法原理与工程实践

> **分析基准：Alibaba Sentinel 1.8.10**
> LeapArray 属于源码级分析，不同版本的实现细节可能存在差异，本文结论以 1.8.10 源码为准。
>
> 作者：shuai96（shuai96@126.com）
> 日期：2026-12-13
> 版本：1.1
> 配套代码：https://github.com/shuai96/sentinel

---

## 目录

- [写在前面](#写在前面)
- [一、滑动窗口算法家族](#一滑动窗口算法家族)
- [二、学习 Sentinel：LeapArray 环形分桶](#二学习-sentinelleaparray-环形分桶)
- [三、自研组件：滑动日志实现](#三自研组件滑动日志实现)
- [四、为什么选择滑动日志？](#四为什么选择滑动日志)
- [五、两种算法的工程对比](#五两种算法的工程对比)
- [六、后续计划：让两种算法在同一个组件中并存](#六后续计划让两种算法在同一个组件中并存)
- [七、总结](#七总结)
- [参考资料与配套代码](#参考资料与配套代码)

---

## 写在前面

限流是高并发系统中非常重要的一项基础能力。

从固定窗口、滑动窗口，到滑动日志、令牌桶和漏桶，不同算法解决的是不同的问题。它们在精度、空间占用、计算成本和流量控制能力之间做出了不同取舍。

最近我花了一些时间研究 Alibaba Sentinel 的滑动窗口实现，重点看了 `LeapArray`、`ArrayMetric` 和 `MetricBucket`。

Sentinel 使用定长环形数组维护时间桶，并通过细粒度并发控制和 `LongAdder` 实现高效的统计能力。

在理解这套设计之后，我又按照自己的业务需求实现了一套通用用户级限流组件。

与 Sentinel 的分桶统计不同，我的组件采用的是另一种思路：**滑动日志（Sliding Log）**。

目前组件已经实现了：

- **LOCAL**：基于 `ConcurrentHashMap + ArrayDeque` 的本地滑动日志。
- **REDIS**：基于 Redis ZSET + Lua 的分布式滑动日志。
- **故障降级**：支持 `FAIL_OPEN`、`FAIL_CLOSED` 和 `LOCAL_FALLBACK`。
- **统一入口**：业务侧只需要使用 `RateLimitExecutor`。
- **监控**：基于 Micrometer 统计限流结果和执行耗时。

本文主要记录三个方面：

1. Sentinel 的分桶滑动窗口是如何实现的。
2. 为什么自研组件选择滑动日志，以及具体实现方式。
3. 两种算法有什么区别，未来应该如何在同一个组件中支持和比较它们。

这不是一次性能评测，而是一次从源码学习到实际工程实现的过程。

---

## 一、滑动窗口算法家族

限流首先需要回答一个问题：

**在最近一段时间 T 内，某个主体已经发起了多少次请求？**

只要涉及最近一段时间，就需要解决时间窗口如何划分、请求如何记录、过期数据如何处理的问题。

常见算法可以分为以下几类：

| 算法 | 核心思想 | 精度 | 空间复杂度（单主体） | 流量控制特点 |
|---|---|---|---|---|
| 固定窗口 | 一个计数器，周期结束后清零 | 临界边界可能产生 2 倍突刺 | O(1) | 无法消除边界突刺 |
| 分桶滑动窗口 | 大窗口切成多个小桶，桶内聚合计数 | 近似，受桶粒度影响 | O(m)，m 为桶数量 | 控制时间段内的总量 |
| 滑动日志 | 保存每条请求的时间戳 | 精确到时间源的分辨率 | O(N)，N 为窗口内请求数 | 严格控制滚动时间窗口内的数量 |
| 令牌桶 | 按固定速率产生令牌 | 取决于令牌生成和消费规则 | O(1) | 控制平均速率，允许一定突发 |
| 漏桶 | 请求进入队列，按固定速率流出 | 取决于队列和调度精度 | O(1) 或 O(队列容量) | 更适合平滑输出流量 |

这里的 O(N) 指单个主体在窗口内最多保存的请求记录数量；整个系统的内存还会受到活跃主体数量影响。

### 1.1 分桶滑动窗口

分桶滑动窗口将一个较大的统计周期拆分成多个固定长度的小桶。

每个桶只保存聚合后的统计值，而不是每次请求的具体时间。

例如：

```text
统计周期：60 秒
桶数量：6
每个桶：10 秒

|----|----|----|----|----|----|
  B0   B1   B2   B3   B4   B5
```

当时间向前推进时，数组中的旧桶会被复用。

查询时，将仍然有效的桶进行聚合。

优点是空间占用固定，不会随着单个主体的请求数量增长。

缺点是统计粒度受桶长度影响，不能精确表示任意时间点上的请求分布。

### 1.2 滑动日志

滑动日志不对请求进行聚合，而是保存每次成功请求的时间戳。

例如：

```text
当前时间：12:01:00
窗口长度：60 秒

请求记录：

12:00:05
12:00:12
12:00:20
12:00:35
12:00:48
```

每次请求到来时：

1. 获取当前时间。
2. 删除窗口之外的旧记录。
3. 统计剩余记录数量。
4. 判断是否达到阈值。
5. 未达到阈值则记录当前请求。

如果阈值是 5，那么窗口内已经有 5 条记录时，第 6 次请求就会被拒绝。

它的优点是能够精确控制滚动时间窗口内的请求数量。

代价是需要保存每条请求的时间戳。

### 1.3 两者的核心区别

可以把它们理解成两种不同的统计方式：

- 分桶滑动窗口：记录每个时间段发生了多少次请求。
- 滑动日志：记录每一次请求具体发生的时间。

前者用聚合换空间和计算效率，后者用更多的记录换取更精确的窗口判断。

一个常见的比喻是：分桶滑动窗口像**电表**——每个时间段读一次累计数，知道大概用了多少，但不知道哪一秒开了空调；滑动日志像**流水账**——每一笔都记着确切时间，能精确回答过去任意区间发生了什么，但账本会随交易量变厚。

---

## 二、学习 Sentinel：LeapArray 环形分桶

Sentinel 的实时统计链路可以概括为：

```text
StatisticSlot
    |
    v
Node / StatisticNode
    |
    v
ArrayMetric
    |
    v
LeapArray
    |
    v
WindowWrap
    |
    v
MetricBucket
```

其中：

- `StatisticSlot` 负责统计请求相关的数据。
- `StatisticNode` 提供统计数据的访问入口。
- `ArrayMetric` 封装指标统计。
- `LeapArray` 管理定长环形时间桶。
- `WindowWrap` 包装时间窗口及其数据。
- `MetricBucket` 保存具体的统计指标。

需要注意：`LeapArray` 是统计数据结构，并不单独完成整个限流决策。限流规则还需要由相应的 FlowSlot 等组件进行判断。

以下分析基于 **Alibaba Sentinel 1.8.10**（2026-05 发布）的源码，具体实现细节应以你所使用的版本为准。

之所以要强调版本，是因为 Sentinel 的流控精度逻辑确实在版本间调整过。例如 1.8.7 的 release note 中有一条 "Refine throttling control behavior of FlowRule: improve accuracy and support maxQps > 1000"，涉及流控统计的精度处理。因此从其他版本迁移过来的读者，建议先对照该版本的 `LeapArray` 与 `FlowRuleChecker` 源码，再判断本文结论是否完全适用。

### 2.1 数据结构

核心数据结构可以简化为：

```java
public abstract class LeapArray<T> {

    protected int windowLengthInMs;

    protected int sampleCount;

    protected int intervalInMs;

    protected final AtomicReferenceArray<WindowWrap<T>> array;
}
```

其中：

| 字段 | 含义 |
|---|---|
| windowLengthInMs | 单个桶的时间长度 |
| sampleCount | 桶的数量 |
| intervalInMs | 总统计周期 |
| array | 固定长度的环形数组 |

构造时：

```java
windowLengthInMs = intervalInMs / sampleCount;
```

Sentinel 的 StatisticNode 中有两套并行统计：

**秒级统计：**

```java
new ArrayMetric(
    SampleCountProperty.SAMPLE_COUNT,
    IntervalProperty.INTERVAL
);
```

默认统计周期为 1000ms，桶数量为 2，因此每个桶为 500ms。

主要用于实时 QPS 等统计。

**分钟级统计：**

```java
new ArrayMetric(60, 60 * 1000, false);
```

总周期为 60 秒，桶数量为 60，因此每个桶为 1000ms。

主要用于分钟级统计和监控数据。

两套结构的目的不同，不是简单地将同一份数据保存两遍。

### 2.2 环形数组的核心思想

假设有 6 个桶：

```text
B0  B1  B2  B3  B4  B5
```

数组长度固定为 6。

当前时间对应的桶下标可以通过时间序号计算：

```java
int idx = (int) (timeId % sampleCount);
```

时间向前推进时，同一个数组下标会被新的时间片复用。

例如：

```text
初始：

B0  B1  B2  B3  B4  B5

时间推进后：

B6  B1  B2  B3  B4  B5
```

B6 复用了 B0 对应的数组位置。

因此，单个统计节点内部的桶数量是固定的，不会因为该节点的请求数量增加而持续增加时间桶。

不过，整个 Sentinel 实例的统计内存仍然会受到资源数量、节点数量和统计维度的影响，不能简单理解成整个系统内存完全固定。

### 2.3 定位当前桶：currentWindow()

`LeapArray.currentWindow()` 是这套实现最值得研究的部分。

它需要解决几个问题：

- 当前数组位置是否还没有桶？
- 当前时间是否仍然属于已有桶？
- 数组位置中的旧桶是否已经过期？
- 当前时间是否发生回退？

核心逻辑可以概括成四个分支：

```java
public WindowWrap<T> currentWindow(long timeMillis) {

    int idx = calculateTimeIdx(timeMillis);

    long windowStart =
            calculateWindowStart(timeMillis);

    while (true) {

        WindowWrap<T> old = array.get(idx);

        if (old == null) {

            // 分支1：CAS 创建新桶

        } else if (windowStart == old.windowStart()) {

            // 分支2：命中当前桶，直接返回

        } else if (windowStart > old.windowStart()) {

            // 分支3：旧桶过期，尝试加锁重置

        } else {

            // 分支4：时间发生回退
            // 返回临时窗口，不覆盖数组中的较新数据

        }
    }
}
```

分别看一下。

**分支1：数组位置为空。**

通过 CAS 创建新的 `WindowWrap`，避免多个线程同时创建同一个桶。

**分支2：命中当前桶。**

这是最重要的快速路径。

如果当前时间仍属于已有桶，直接返回已有对象，不需要获取 `updateLock`。

之后通过 `MetricBucket` 中的 `LongAdder` 更新指标。

这里需要准确理解：`currentWindow()` 的快速路径不需要获取桶重置锁，但 `LongAdder` 自身仍可能通过 CAS 更新内部计数单元。因此不能简单将整个统计过程描述成绝对没有任何原子操作。

**分支3：旧桶已经过期。**

如果新时间窗口比数组中保存的窗口更新，就需要重置旧桶。

此时通过 `updateLock.tryLock()` 控制重置过程，避免多个线程同时修改同一个桶。

**分支4：时间回退。**

如果计算得到的窗口开始时间比数组中已有窗口更早，说明时间发生了回退。

Sentinel 不会直接覆盖数组中较新的桶，而是返回一个临时窗口。

这样可以避免时间回拨破坏已经记录的较新统计数据。

需要注意，这个临时窗口不会替换数组中的正式窗口，因此不能将其理解成完整的时钟回拨恢复机制。

### 2.4 读取统计数据：惰性过滤

Sentinel 并不依赖一个后台清理线程不断删除过期桶。

读取统计数据时，会遍历数组并过滤已经过期的窗口。

逻辑可以概括为：

```java
public boolean isWindowDeprecated(
        long time,
        WindowWrap<T> window
) {
    return time - window.windowStart() > intervalInMs;
}
```

如果窗口已经超出统计周期，就不再参与统计。

当新的时间片需要使用某个数组位置时，旧桶会被重置复用。

这是一种惰性淘汰机制：

- 不需要为每个窗口创建独立清理任务。
- 数组长度固定。
- 时间推进时自然复用旧桶。

### 2.5 分桶法的精度问题

分桶法最大的特点是：它只能按照桶的粒度进行统计。

例如：

```text
统计周期：60 秒
桶数量：6
桶长度：10 秒
阈值：100
```

假设请求速率为每秒 20 次：

```text
00:05 - 00:10
允许 100 次

之后达到阈值，拒绝请求

01:00 - 01:05
旧桶被复用，又允许 100 次
```

那么在实际滚动区间：

```text
00:05 - 01:05
```

可能包含 200 次请求。

也就是说，统计窗口虽然是 60 秒，但由于旧桶以 10 秒为粒度整体复用，实际滚动区间可能出现接近 2 倍阈值的突刺。

桶越细，精度越高，但需要维护更多桶，读取聚合时也需要处理更多数据。

这就是分桶法的核心取舍：

**用有限的统计精度，换取固定的空间占用和较低的统计成本。**

### 2.6 从 Sentinel 学到的设计思想

我认为 Sentinel 的实现有三个值得借鉴的地方：

1. **细粒度并发控制**：正常命中当前桶时不需要获取桶重置锁。
2. **定长数据结构**：单个统计节点的桶数量固定，不随该节点的请求数量增长。
3. **惰性淘汰**：过期桶在读取时过滤，在后续时间推进时重置复用。

这些思想对后面的自研组件也有启发。

虽然两者使用的数据结构不同，但都需要解决同主体并发、状态回收和时间窗口边界问题。

---

## 三、自研组件：滑动日志实现

配套代码：

[https://github.com/shuai96/sentinel](https://github.com/shuai96/sentinel)

当前项目实现了一套基于 Spring Boot 的通用用户级限流 Starter：

```text
rate-limiter-spring-boot-starter
```

业务侧统一使用：

```java
RateLimitExecutor
```

目前支持两种存储实现：

- LOCAL：本地 JVM。
- REDIS：分布式共享状态。

这里要区分两个概念：

- `type` 表示存储实现方式。
- 当前实际使用的算法是滑动日志。

也就是说，LOCAL 和 REDIS 并不是两种限流算法，而是滑动日志在不同存储环境下的两种实现。

### 3.1 LOCAL：ArrayDeque + synchronized

本地实现使用：

```java
ConcurrentHashMap<String, UserWindow>
```

每个主体对应一个独立的窗口对象。

窗口对象内部维护：

```java
private final Deque<Long> requests =
        new ArrayDeque<>();

private long lockedUntilNanos;

private long lastAccessNanos;
```

其中：

- `requests` 保存请求时间戳。
- `lockedUntilNanos` 保存锁定截止时间。
- `lastAccessNanos` 保存最后访问时间。

为什么选择 `ArrayDeque`？

因为每个主体只需要按照请求发生顺序记录时间戳：

- 新请求从队尾插入。
- 过期请求从队头删除。
- 只需要查询队列长度。

它不需要支持任意位置的插入、删除，因此没有必要使用链表结构。

核心逻辑：

```java
synchronized (userWindow) {

    long now = System.nanoTime();

    userWindow.lastAccessNanos = now;

    // 1. 先检查锁定状态
    if (userWindow.lockedUntilNanos != 0L
            && now - userWindow.lockedUntilNanos < 0) {

        return RateLimitResult.reject(
                RejectReason.RATE_LIMITED,
                toMillisCeil(
                        userWindow.lockedUntilNanos - now
                )
        );
    }

    // 2. 清理过期请求
    cleanStaleRequests(userWindow, now);

    // 3. 判断是否达到阈值
    if (userWindow.requests.size() >= maxRequestsCount) {

        if (lockSizeNanos > 0) {
            userWindow.lockedUntilNanos =
                    now + lockSizeNanos;
        }

        return RateLimitResult.reject(
                RejectReason.RATE_LIMITED,
                retryAfterReject(userWindow, now)
        );
    }

    // 4. 放行并记录请求时间
    userWindow.requests.offerLast(now);

    return RateLimitResult.allow();
}
```

这里有几个重要细节。

**第一，先检查锁定状态，再清理队列。**

不能因为请求队列已经为空，就绕过尚未结束的锁定期。

**第二，被拒绝的请求不进入队列。**

队列只记录成功放行的请求。

**第三，同主体串行，不同主体并行。**

同一个主体使用同一个窗口对象，因此请求由同一把锁保护。

不同主体对应不同窗口对象，不需要竞争同一把锁。

这避免了整个限流器使用一把全局锁带来的性能问题。

### 3.2 窗口边界

本地实现采用：

```text
[now - windowSize, now]
```

左边界包含在窗口内。

因此，清理时必须严格判断：

```java
long windowStart = now - windowSizeNanos;

while (!userWindow.requests.isEmpty()) {

    long oldest = userWindow.requests.peekFirst();

    if (oldest - windowStart < 0) {
        userWindow.requests.pollFirst();
    } else {
        break;
    }
}
```

只有严格小于左边界的记录才会被删除。

这样可以避免 LOCAL 和 REDIS 两种实现出现不同的边界语义。

### 3.3 为什么使用 System.nanoTime()

本地实现使用：

```java
System.nanoTime()
```

而不是：

```java
System.currentTimeMillis()
```

原因是：

限流关注的是时间间隔，而不是实际日期时间。

`System.nanoTime()` 提供单调递增的时间源，不受系统时钟正常校时、时区调整等墙上时钟变化影响。

比较截止时间时，使用差值：

```java
now - deadline < 0
```

而不是直接比较绝对时间戳。

在时间间隔小于半个 long 数值范围的前提下，这种方式能够正确处理 `nanoTime()` 的数值回绕。

### 3.4 LOCAL 窗口回收

如果每个用户都创建一个窗口对象，那么随着用户数量增长，Map 中的窗口也会不断增加。

因此组件增加了惰性回收机制。

回收条件主要包括：

1. 超过空闲时间。
2. 当前没有处于锁定状态。
3. 队列中的请求记录已经全部过期。
4. 当前窗口对象仍然是 Map 中对应主体的有效对象。

同时，通过 `AtomicLong + CAS` 控制全量扫描的执行权。

需要说明一个当前实现的限制：

窗口数量低于 128 时，不触发全量扫描；达到阈值后，才会按照回收间隔进行惰性清理。

因此，回收不是一个实时定时任务，而是由后续请求驱动的。

### 3.5 REDIS：ZSET + Lua

本地限流只适用于单 JVM。

多实例部署时，如果每台服务器都使用自己的内存 Map，那么同一个用户在不同实例上的限流状态是不共享的。

例如：

```text
实例 A：允许 10 次
实例 B：允许 10 次
实例 C：允许 10 次
```

如果负载均衡将请求分散到三个实例，整体额度可能扩大到原来的 3 倍。

因此，分布式场景需要一个共享状态存储。

这里选择 Redis ZSET。

每条请求对应一条 ZSET 记录：

```text
Key:

app:rate-limit:sms-rule:{subject:digest}:requests

Score:

请求时间戳（Redis TIME，微秒）

Member:

UUID
```

为什么 Member 使用 UUID？

因为同一微秒内可能有多次请求。

如果直接使用时间戳作为 Member，ZSET 中相同 Member 的记录会被覆盖，导致请求数量统计不准确。

使用 UUID 可以保证每次请求拥有独立的 Member。

### 3.6 为什么使用 Redis TIME

分布式部署时，不同应用实例的系统时间可能存在偏差。

如果每台机器都使用自己的时间戳写入 Redis，可能造成窗口判断不一致。

因此这里统一使用 Redis：

```lua
local time = redis.call('TIME')

local now =
    tonumber(time[1]) * 1000000
    + tonumber(time[2])
```

这样所有应用实例的请求时间都由 Redis 提供。

需要注意：Redis TIME 仍然是 Redis 服务端的墙上时钟，不是单调时钟。如果 Redis 所在主机发生时钟跳变，仍可能影响时间窗口判断。

### 3.7 Lua 原子执行

Redis 限流需要保证下面的操作不能被其他请求插入：

1. 检查锁定状态。
2. 删除窗口外记录。
3. 统计请求数量。
4. 判断是否达到阈值。
5. 记录当前请求。
6. 更新 Key TTL。

如果这些步骤由 Java 分别执行，多个请求可能同时读取到相同的请求数量，最终突破阈值。

因此，将完整判断过程放进一个 Lua 脚本。

核心逻辑：

```lua
-- 1. Redis 统一时间源
local time = redis.call('TIME')

local now =
    tonumber(time[1]) * 1000000
    + tonumber(time[2])

local maxCount = tonumber(ARGV[1])
local windowMicros = tonumber(ARGV[2])
local lockMillis = tonumber(ARGV[3])

-- 2. 检查锁定
if redis.call('EXISTS', KEYS[2]) == 1 then

    local ttl = redis.call('PTTL', KEYS[2])

    if ttl < 0 then
        ttl = 0
    end

    return {0, ttl, 1}
end

-- 3. 清理窗口外记录
local windowStart = now - windowMicros

redis.call(
    'ZREMRANGEBYSCORE',
    KEYS[1],
    '-inf',
    '(' .. string.format('%.0f', windowStart)
)

-- 4. 统计窗口内请求数量
local count = redis.call('ZCARD', KEYS[1])

-- 5. 达到阈值则拒绝
if count >= maxCount then

    local retry = 0

    if lockMillis > 0 then

        redis.call(
            'SET',
            KEYS[2],
            '1',
            'PX',
            string.format('%.0f', lockMillis)
        )

        retry = lockMillis

    else

        local oldest = redis.call(
            'ZRANGE',
            KEYS[1],
            0,
            0,
            'WITHSCORES'
        )

        if oldest[2] then
            retry = math.ceil(
                (tonumber(oldest[2])
                + windowMicros
                - now) / 1000
            )

            if retry < 0 then
                retry = 0
            end
        end
    end

    return {0, retry, 2}
end

-- 6. 放行并记录
redis.call(
    'ZADD',
    KEYS[1],
    string.format('%.0f', now),
    ARGV[4]
)

redis.call(
    'PEXPIRE',
    KEYS[1],
    string.format('%.0f', ARGV[5])
)

return {1, 0, 0}
```

上面是核心逻辑示例，完整实现还包括 Java 参数传递、脚本结果解析和异常处理，具体以仓库中的 `RedisUserRateLimiter` 为准。

整个限流判断在一个 Lua 脚本中完成，因此同一 Redis Key 的判断、清理和记录具备原子性。

### 3.8 Redis Cluster 的 Hash Tag

Redis Cluster 下，Lua 脚本访问的多个 Key 必须处于同一个 Slot。

因此请求 Key 和锁定 Key 使用相同的 Hash Tag：

```text
app:rate-limit:sms-rule:{subject:digest}:requests

app:rate-limit:sms-rule:{subject:digest}:lock
```

Redis Cluster 只使用花括号中的内容计算 Slot。

因此，同一个主体对应的两个 Key 会落到同一个 Slot，可以在一个 Lua 脚本中完成操作。

这里也有一个值得注意的取舍：

当前设计使用主体摘要作为 Hash Tag，因此同一个主体的不同规则也会落到同一个 Slot。

这简化了同主体多规则的 Key 组织方式，但如果某个主体成为极端热点，也需要关注 Redis Cluster 的 Slot 热点问题。

### 3.9 HMAC 隐藏主体信息

限流主体可能是：

- 用户 ID。
- 手机号。
- IP。
- 设备 ID。

这些数据不应该直接出现在 Redis Key 中。

因此使用 HMAC-SHA256 对主体进行摘要：

```text
USER:10001
    |
    v
HMAC-SHA256
    |
    v
固定长度摘要
    |
    v
Redis Key
```

与直接使用普通 Hash 相比，HMAC 需要密钥才能生成匹配的摘要。

实现中要求：

- 所有应用实例使用相同密钥。
- 密钥至少 32 字节。
- 生产环境通过安全配置注入。
- 第一版不支持动态刷新密钥。

密钥变化会导致主体摘要发生变化，相当于 Redis 限流 Key 整体迁移。

### 3.10 故障降级

除了正常的限流判断，组件还要回答一个运维问题：Redis 挂了怎么办？

降级只对**基础设施异常**触发，不对程序缺陷触发。支持三种策略：

| 策略 | 行为 | 适用场景 |
|---|---|---|
| `FAIL_OPEN` | 放行所有请求 | 限流不是硬性要求，可用性优先 |
| `FAIL_CLOSED` | 拒绝所有请求 | 安全强相关，宁可误拒不可放行 |
| `LOCAL_FALLBACK` | 转为本地滑动日志限流 | 既要保护系统又要保留限流能力 |

`LOCAL_FALLBACK` 是三者里最实用的折中：Redis 故障期间用单机内存兜底，虽然多实例下总额度会放大，但至少不会完全裸奔。

需要承认一个当前限制：降级到本地后，本地窗口的尺寸与 Redis 规则并不完全一致，配置校验只会给出告警而不阻断。这是有意的取舍——故障时优先保证可用，而不是追求精确。

---

## 四、为什么选择滑动日志？

Sentinel 的分桶方案非常优秀，但它解决的是通用统计场景下的高效统计问题。

我目前的业务场景主要是用户级防刷，例如：

| 场景 | 阈值示例 |
|---|---|
| 短信发送 | 10 次 / 10 分钟 |
| 登录 | 5 次 / 分钟 |
| 用户注册 | 3 次 / 小时 |
| 附件上传 | 100 次 / 10 分钟 |

这些规则有几个共同特点：

**第一，阈值比较小。**

每个用户只需要保存几十条或几百条时间戳，内存开销通常可以接受。

**第二，比较关注窗口边界的准确性。**

例如短信发送和注册防刷，不希望因为桶边界复用而出现明显的额度突刺。

**第三，需要分布式共享状态。**

Redis ZSET 可以自然地表达每次请求的时间戳，再通过 Lua 完成原子判断。

所以目前选择滑动日志，而不是分桶滑动窗口。

这并不是说滑动日志在所有场景下都更好，而是它更符合当前的业务约束。

---

## 五、两种算法的工程对比

| 维度 | Sentinel 分桶统计 | 自研滑动日志 |
|---|---|---|
| 统计模型 | 每桶一个聚合计数 | 每次请求一条时间戳 |
| 精度 | 近似，受桶粒度影响 | 精确到时间源的分辨率 |
| 空间 | O(桶数量)，单节点固定 | O(窗口内最大请求数量) |
| 本地写入 | 桶定位 + LongAdder 更新 | 队列入队 |
| 本地清理 | 过期过滤 + 桶复用 | 从队头删除过期记录 |
| Redis 实现 | 需要额外设计分桶数据结构 | ZSET + Lua |
| 并发 | CAS、LongAdder、桶重置锁 | 窗口对象锁 / Redis Lua |
| 时间源 | 墙上时钟 | nanoTime / Redis TIME |
| 主要目标 | 高效统计 | 精确控制滚动窗口内的请求数量 |

需要注意复杂度的差别：

LOCAL 滑动日志通常是队头清理加队尾插入。一次请求可能需要删除多条过期记录，但每条记录只会被插入和删除一次，因此具有较好的摊还复杂度。

REDIS 滑动日志则不能简单描述为 O(1)：

- `ZCARD`：O(1)。
- `ZADD`：O(log N)。
- `ZREMRANGEBYSCORE`：O(log N + M)，其中 M 是本次删除的元素数量。

因此，Redis 滑动日志的成本与窗口内的记录数量和过期记录数量有关。

两种实现虽然使用相同的限流语义，但底层计算成本并不相同。

---

## 六、后续计划：让两种算法在同一个组件中并存

目前组件只实现了滑动日志。

下一步，我计划在现有组件中增加一套分桶滑动窗口实现。

目标不是替换当前算法，而是让两种算法可以在同一个限流组件中切换。

### 6.1 增加 algorithm 配置

目前：

```yaml
user-rate-limiter:
  type: REDIS
```

这里的 `type` 代表存储实现。

未来可以增加：

```yaml
user-rate-limiter:
  type: REDIS
  algorithm: SLIDING_LOG
```

或者：

```yaml
user-rate-limiter:
  type: REDIS
  algorithm: SLIDING_WINDOW
```

两个维度分别负责：

- `type`：状态存储在哪里。
- `algorithm`：使用什么限流算法。

这样可以组合成：

| 存储实现 | 滑动日志 | 分桶滑动窗口 |
|---|---|---|
| LOCAL | 支持 | 计划支持 |
| REDIS | 支持 | 计划支持 |

业务代码仍然只依赖：

```java
RateLimitExecutor
```

无需感知算法实现。

### 6.2 实现两套分桶限流器

LOCAL 版本：

- 环形数组。
- 桶级聚合计数。
- CAS 初始化与重置。
- 细粒度并发控制。

REDIS 版本：

- Redis Hash 或其他适合分桶的数据结构。
- Lua 原子完成桶定位、过期处理和计数。
- 保持 Redis Cluster Key 同 Slot。

### 6.3 做同口径性能测试

真正有价值的不是再写一张理论对比表，而是用相同的条件进行测试。

重点对比：

1. 同等阈值下的精度误差。
2. 单主体内存占用。
3. 高并发下的吞吐量。
4. 不同主体数量下的内存变化。
5. Redis ZSET 和分桶结构的内存差异。
6. Redis Lua 执行耗时。
7. 不同桶数量对精度和性能的影响。

同时在 Micrometer 指标中增加：

```text
algorithm
```

让不同算法的拒绝率、执行耗时和降级情况可以放在同一套监控面板中比较。

### 6.4 最终希望达到的效果

使用者可以根据实际业务选择算法：

- 阈值小、主体明确、要求严格的滚动窗口控制：滑动日志。
- 高 QPS、主体数量多、内存敏感且允许桶粒度误差：分桶滑动窗口。
- 需要控制请求输出速率：令牌桶或漏桶。

---

## 七、总结

这次学习 Sentinel，最大的收获并不是记住了 `LeapArray` 的代码，而是理解了它背后的工程取舍。

分桶滑动窗口通过定长环形数组、桶复用和聚合统计，将内存占用和计算成本控制在一个较稳定的范围内。

滑动日志则通过保存每次请求的时间戳，换取更加精确的滚动窗口判断。

两者并没有绝对的优劣。

真正重要的是先理解业务需要控制什么，再决定采用什么算法。

目前自研组件已经完成了 LOCAL、REDIS 两套滑动日志实现，接下来会把分桶滑动窗口也补充进去。

希望最终能够在同一套组件、同一套规则和同一套测试环境下，真正验证两种算法的性能与精度差异。

**读懂成熟框架的设计，再结合自己的业务亲手实现一次，最后用测试数据验证取舍，这才是源码学习真正有价值的地方。**

---

## 参考资料与配套代码

### 参考资料

- [Alibaba Sentinel GitHub](https://github.com/alibaba/Sentinel)
- [Alibaba Sentinel Releases（本文基于 1.8.10）](https://github.com/alibaba/Sentinel/releases/tag/1.8.10)
- [Alibaba Sentinel 滑动窗口实现原理 - Alibaba Cloud](https://www.alibabacloud.com/blog/596984)
- [Alibaba Sentinel How it works](https://github.com/alibaba/Sentinel/wiki/How-it-works)

> 版本提示：Sentinel 的版本线为 `1.x`（1.8.10 为当前最新稳定版），另有 `2.0.0-alpha` 探索分支。网上流传的 "Sentinel 3.x" 说法并不存在，请以官方 Releases 为准。

### 配套代码

[https://github.com/shuai96/sentinel](https://github.com/shuai96/sentinel)

- **Maven 坐标**：`cn.shuai.learn.sentinel:rate-limiter-spring-boot-starter:1.0`
- **LOCAL 滑动日志**：`src/main/java/cn/shuai/learn/ratelimiter/local/LocalUserRateLimiter.java`
- **REDIS 滑动日志 + Lua**：`src/main/java/cn/shuai/learn/ratelimiter/redis/RedisUserRateLimiter.java`
- **降级装饰器**：`src/main/java/cn/shuai/learn/ratelimiter/redis/RedisFallbackRateLimiter.java`
- **统一入口**：`src/main/java/cn/shuai/learn/ratelimiter/core/RateLimitExecutor.java`
- **Micrometer 监控**：`src/main/java/cn/shuai/learn/ratelimiter/monitoring/MicrometerRateLimiterListener.java`
- **滑动窗口实现**：规划中，将在上述仓库补充，与滑动日志同组件对比（见第六节）
