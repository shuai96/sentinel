# 通用用户限流组件（User Rate Limiter）

一个基于 Spring Boot 4.2 的用户级限流 Starter：单 JVM 用 LOCAL（滑动日志），多实例用 REDIS（Lua + ZSET），
业务侧只面向统一入口 `RateLimitExecutor`，不感知底层实现。Redis 故障时支持三级降级，并内置 Micrometer 指标。

> 说明：工程目录名沿用 `sentinel`，但本项目是**自研限流组件**，与 Alibaba Sentinel 无依赖关系。

## 项目信息

| 项 | 内容 |
| --- | --- |
| 版本 | **1.0** |
| 作者 | shuai96 |
| 邮箱 | shuai96@126.com |
| 更新日期 | 2026-12-13 |
| Maven 坐标 | `cn.shuai.learn.sentinel:rate-limiter-spring-boot-starter:1.0` |

## 特性

- **双实现，配置切换**：`type=LOCAL` / `type=REDIS`，启动后固定，业务代码零改动。
- **滑动日志精确计数**：按主体记录请求时间戳，窗口 `[now-window, now]` 含左边界，无固定窗口的边界突刺问题。
- **超限锁定**：触发阈值后可额外锁定一段时间，锁定期间直接拒绝并给出 `retryAfterMillis`。
- **Redis 原子性**：判断、清理、计数、锁定、记录全部在单个 Lua 脚本内完成，无竞态。
- **故障降级**：仅对确认的基础设施故障（连接失败、超时）降级，程序缺陷异常不会被掩盖。
- **伪匿名的主体标识**：Redis Key 中不出现手机号 / IP / 用户 ID，只存 HMAC-SHA256 摘要；日志与 `toString()` 也不输出原始主体。
  摘要本身是稳定的，可用于关联同一主体，属伪匿名而非完全匿名：抗穷举能力取决于密钥强度，密钥一旦泄露，手机号这类小空间主体可被离线枚举。
- **低基数监控**：Micrometer 计数器 + 耗时 Timer，标签严格限制为低基数字段（不含 userId、手机号、IP）。
- **规则即 Bean**：规则 ID 就是 Spring Bean 名，业务用 `@Resource(name = "规则ID")` 注入。

## 技术栈

| 项 | 版本 |
| --- | --- |
| Spring Boot | 4.2.0 |
| JDK | 21（运行验证于 23） |
| Redis 客户端 | Lettuce（Spring Data Redis） |
| 指标 | Micrometer（宿主提供 MeterRegistry） |
| 校验 | Jakarta Bean Validation |
| 构建 | Maven |

## 快速开始

### 1. 引入依赖

本项目是纯组件库，不包含 Web 层、可执行应用和 Actuator。宿主应用引入本 Starter：

```xml
<dependency>
    <groupId>cn.shuai.learn.sentinel</groupId>
    <artifactId>rate-limiter-spring-boot-starter</artifactId>
    <version>1.0</version>
</dependency>
```

组件的编译期强依赖只有三项，会随 Starter 一起传导，宿主无需重复引入：
`spring-boot-starter-validation`（配置校验）、`spring-boot-starter-data-redis`（Redis 限流）、
`micrometer-core`（内置监听器编译所需）。其中 `StringRedisTemplate` 与 `MeterRegistry`
的类型出现在自动装配方法签名里，因此这两类必须在 classpath 中。

指标后端由宿主提供，例如引入 Actuator 以获得 `MeterRegistry` Bean，内置监听器才会生效：

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
```

> 若需要"LOCAL 模式完全不依赖 Redis"，需把 Redis 自动装配拆成独立配置类并用
> `@ConditionalOnClass(StringRedisTemplate.class)` 隔离，当前版本未做此拆分。

自动装配入口通过 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册，
打成 jar 后引入即生效。内置 Micrometer 监听器只在宿主提供 `MeterRegistry` Bean 且
`monitoring.enabled=true` 时注册；业务自定义 Listener 不受该开关影响。

### 2. 配置规则

在 `application.yaml` 定义规则，规则 ID 同时是 Bean 名：

```yaml
user-rate-limiter:
  type: LOCAL                       # LOCAL 或 REDIS
  monitoring:
    enabled: true
  rules:
    login-rule:                     # Bean 名 = login-rule
      max-requests-count: 5         # 窗口内最多 5 次
      window-size-seconds: 60       # 窗口 60 秒
      lock-size-seconds: 900        # 超限后锁定 15 分钟
      idle-timeout-seconds: 1800    # 本地窗口空闲回收时间
```

### 3. 业务调用

```java
@Service
public class LoginService {

    @Resource(name = "login-rule")
    private RateLimitExecutor rateLimiter;

    public RateLimitResult login(String phone) {
        RateLimitResult result = rateLimiter.acquire(SubjectKey.phone(phone));
        if (!result.isAllowed()) {
            // result.getRejectReason() 区分限流 / Redis 故障
            // result.getRetryAfterMillis() 可写入 Retry-After 响应头
        }
        return result;
    }
}
```

`SubjectKey` 提供四类工厂方法，避免不同主体类型被误认为同一主体：

| 方法 | 说明 |
| --- | --- |
| `SubjectKey.user(Long)` | 用户维度 |
| `SubjectKey.phone(String)` | 手机号，必须是 E.164 格式（如 `+8613800138000`）；只校验格式，不验证号码真实性与归属 |
| `SubjectKey.ip(String)` | **校验** IPv4 / IPv6 字面量，不做标准化：IPv6 的各种等价写法（`::1` 与 `0:0:0:0:0:0:0:1`、全大写、内嵌 IPv4）会被当成不同主体，需调用方先统一格式 |
| `SubjectKey.device(String)` | 设备 ID |

> `ip()` 只做「是否是合法地址」的判断：IPv4 走点分十进制严格校验（拒绝前导零、越界数值），IPv6 交给 `InetAddress` 解析（含冒号的字面量不触发 DNS）。
> 它**不会**把 `2001:DB8:0:0:0:0:0:1` 折叠成 `2001:db8::1`。若同一客户端可能以多种写法上报，应先在网关层做 IP 规范化再传入，否则限流会被同一地址的不同写法绕过。

### 4. 构建与测试

```bash
mvn test
```

测试使用 `src/test/resources/application.yaml` 中的 LOCAL 配置，覆盖本地窗口边界与并发、锁定与回收、
三种降级策略、Executor 事件隔离、Micrometer 指标、配置校验以及按规则名注入的 Spring 集成；
REDIS 装配测试只验证对象创建，不连接 Redis。

## 配置参考

### 全局配置

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `user-rate-limiter.type` | 无（必填） | `LOCAL` / `REDIS`，启动后固定 |
| `user-rate-limiter.monitoring.enabled` | `true` | 是否注册内置 Micrometer 监听器，不影响业务自定义 Listener |
| `user-rate-limiter.redis.key-prefix` | `app:rate-limit` | Redis Key 前缀 |
| `user-rate-limiter.redis.timeout-millis` | `100` | Redis 命令超时，同步到 Lettuce 客户端 |
| `user-rate-limiter.redis.fallback-strategy` | `LOCAL_FALLBACK` | `FAIL_OPEN` / `FAIL_CLOSED` / `LOCAL_FALLBACK` |
| `user-rate-limiter.redis.subject-key.algorithm` | `HMAC_SHA256` | 第一版仅支持此项 |
| `user-rate-limiter.redis.subject-key.secret` | 无 | HMAC 密钥，至少 32 字节，**生产必须注入** |

### 单条规则

| 配置项 | 约束 | 说明 |
| --- | --- | --- |
| `max-requests-count` | ≥ 1 | 窗口内最大请求数 |
| `window-size-seconds` | ≥ 1，≤ 7 天 | 滑动窗口长度 |
| `lock-size-seconds` | ≥ 0，≤ 7 天 | 超限后锁定时长，`0` 表示不额外锁定 |
| `idle-timeout-seconds` | ≥ 1 | 本地窗口对象空闲回收时间（仅 LOCAL 使用） |

规则 ID 必须匹配 `^[a-zA-Z][a-zA-Z0-9_-]{0,63}$`，且不能与已有 Spring Bean 同名。
配置在启动阶段完成字段校验、跨字段校验与 Bean 名冲突校验，失败即快速启动失败。

Bean 名校验覆盖三类占用：规则 ID 与已有 Bean / 别名冲突、配置对象的全限定类名被占用、
以及 Spring Boot 标准命名的配置 Bean（`<prefix>-<全限定类名>`）被占用。三者任一冲突都在启动时直接报错，
不会留到运行期才暴露成 `NoUniqueBeanDefinitionException`。

## 设计要点

### 限流算法

- **LOCAL**：每个主体一个滑动日志队列，用 `ConcurrentHashMap` + 窗口对象级 `synchronized` 实现
  不同主体并行、同一主体串行。空闲窗口由请求线程惰性回收，多轮 CAS 保证同一时刻只有一个线程做全量扫描。
- **REDIS**：ZSET 记录请求（score 为 Redis `TIME` 的微秒时间戳，member 为 UUID），
  锁定状态用独立带 TTL 的 Key。请求 Key 与锁定 Key 共享 `{subject:digest}` Hash Tag，
  在 Redis Cluster 中落到同一 Slot，保证单脚本原子操作。

### 降级策略

仅 `RateLimitInfrastructureException`（连接失败、命令超时等）触发降级：

| 策略 | 行为 | 适用场景 |
| --- | --- | --- |
| `FAIL_OPEN` | 放行并标记 `degraded` | 可用性优先 |
| `FAIL_CLOSED` | 拒绝并标记 `degraded` | 安全保护优先 |
| `LOCAL_FALLBACK` | 用本地限流器兜底并标记 `degraded` | 尽力保护，额度与 Redis 不完全一致 |

### 拒绝语义：`retryAfterMillis`

拒绝结果（`RATE_LIMITED` / `REDIS_ERROR`）返回的建议重试时间**最小为 1ms**，不会出现 0：

- 锁定中：返回锁定剩余时长。
- `lock-size-seconds=0`（不额外锁定）：返回窗口内最早一条请求移出窗口所需的时间。
- Redis 侧时间是微秒精度，换算成毫秒向上取整后仍可能得到 0；若把 0 透传给调用方，客户端会立即重试并再次被拒，形成无效忙等。

### LOCAL 全量回收的尾延迟

窗口回收借请求线程执行，全量扫描的代价是**由触发该轮扫描的那个请求承担**的：

| 场景 | 单轮扫描成本（估算） | 影响 |
| --- | --- | --- |
| 1 万窗口 | 遍历 + 每窗口取锁，约 0.5–2 ms | 可忽略 |
| 10 万窗口 | 约 5–20 ms | 偶发 P99 抬升 |
| 100 万窗口 | 约 50–300 ms | 单请求明显卡顿，且会与热点窗口抢锁 |

成本构成：`ConcurrentHashMap` 弱一致遍历 + 每个条目一次 `synchronized(userWindow)` + 一次 `nanoTime()`。
真正放大的不是遍历，而是**逐窗口取锁**——扫描线程会与正在处理请求的线程争用同一把窗口锁。

当前有三重约束把频率压住了：窗口数 < 128 不扫描、两次扫描间隔 ≥ 60s、CAS 保证同一时刻只有一个线程扫描。
所以这是一个「低频长尾」问题，而不是持续开销。但在**百万级窗口**（例如按设备或 IP 限流的大流量站点）确实可能出现秒级抖动。

若后续要压这条长尾，三个方向（均未在当前版本实现）：

1. **扫描预算**：每轮只处理固定条目数（如 4096），剩余留给下一轮——需要注意遍历顺序固定会导致后段条目饿死，需配合随机起点或轮转游标。
2. **分片扫描**：按 Key 哈希分成 N 段，每轮只扫一段，把一次 O(N) 摊成 N 次 O(N/n)。
3. **换成带容量上限的缓存**（如 Caffeine `expireAfterAccess` + `maximumSize`）：回收交给成熟实现，代价是引入额外依赖，并把「精确控制回收时机」变成「近似」。

评估前的建议：先用真实主体基数压测确认是否真的踩到这条长尾，再决定是否引入上述复杂度。

### 监控指标

| 指标 | 类型 | 标签 |
| --- | --- | --- |
| `rate_limiter_requests_total` | Counter | `rule`, `type`, `result`, `degraded`, `reason`, `degradation_error` |
| `rate_limiter_execution_duration` | Timer | `rule`, `type` |
| `rate_limiter_errors_total` | Counter | `rule`, `type`, `error` |

`degradation_error` 同样不是异常类名，而是收敛后的固定分类。降级类型原先直接取 `cause.getClass().getSimpleName()`，
宿主升级 Redis 客户端或引入自定义数据访问异常都会带来新类名，标签基数会随依赖变化失控：

| 标签值 | 含义 |
| --- | --- |
| `none` | 未降级 |
| `connection` | 连接失败（`*Connection*`） |
| `timeout` | 命令/连接超时（`*Timeout*`，优先于 connection 判定） |
| `protocol` | 脚本协议错位、返回值无法解析 |
| `other` | 其余未分类的降级原因 |

原始异常类型仍保留在 `RateLimitResult.getDegradationErrorType()` 与 `RateLimiterEvent` 中，供业务日志与告警使用，只是不作为指标标签。

`rate_limiter_errors_total` 的 `error` 标签不是异常类名，而是收敛后的固定分类，避免自定义异常导致指标基数膨胀：

| 标签值 | 含义 |
| --- | --- |
| `infrastructure` | Redis 连接失败、命令超时等基础设施异常 |
| `illegal_argument` | 参数非法（如空主体、非法 IP） |
| `illegal_state` | 状态异常（如脚本返回值无法解析） |
| `null_pointer` | 空指针 |
| `other` | 其余未分类异常 |

`rate_limiter_execution_duration` 同时统计正常结果与异常请求的耗时。故障期间（如 Redis 超时）的延迟会直接反映在 P99 上，不会因为只统计成功请求而失真。

指标 Meter 按标签组合缓存，避免每次请求重复构造 Tag 与查找注册表。

## 测试

```bash
mvn test
```

覆盖：窗口边界、锁定与到期、并发精确放行、规则隔离、窗口惰性回收（阈值触发、锁定期保护、回收后重建）、
规则停用语义、Bean 名冲突（规则 ID / 配置对象双重命名）、事件分发与异常隔离、三种降级策略、
Lua 返回协议解析（4 种结果码 + `allowed` 与结果码双向校验 + 重试时间下限 + 异常分支）、
配置校验、Spring 自动装配与按名注入、监控指标输出与异常/降级类型分类。

REDIS 模式另有装配测试（不连接真实 Redis）。**真实 Lua 行为尚未验证**：脚本原子性、ZSET 窗口边界、
Key TTL、Cluster 同 Slot 均需真实 Redis，补齐需引入 Testcontainers 与 Docker 环境。

## 生产环境建议

- **必须注入随机 HMAC 密钥**：配置 `RATE_LIMIT_HMAC_SECRET` 环境变量（≥ 32 字节随机值）。
  仓库内测试配置使用的 `test-only-secret-...` 仅用于单元测试，绝不可用于生产。
- **多实例部署用 REDIS**：LOCAL 是单 JVM 状态，多实例下各算各的，实际阈值会被放大 N 倍。
- **超时保持一致**：`redis.timeout-millis` 与 `spring.data.redis.timeout` 建议同值，
  前者会修改共享的 Lettuce 客户端超时，会影响应用内其他 Redis 操作。
- **关注降级告警**：对 `rate_limiter_requests_total{degraded="true"}` 设置告警，及时发现 Redis 故障。
- **规则停用**：`RateLimiterRegistry.disable()` 会移除注册映射，但已注入的 Bean 仍保留，
  后续调用抛 `RateLimiterRuleDisabledException`。调用方应通过 Registry 动态查询，不要长期缓存 Bean 引用。

## 已知限制

- `type` 启动后固定，不支持运行时在 LOCAL / REDIS 间切换（涉及限流状态迁移）。
- 规则停用是逻辑停用，不物理删除 Spring Bean，需重启才彻底移除。停用后仍持有 Executor 引用的调用方会收到 `RateLimiterRuleDisabledException`。
- LOCAL 模式下窗口数长期低于 128（`CLEAN_MIN_SIZE`）时不会触发全量回收，属性能与内存的权衡。
- LOCAL 全量回收由单个请求线程承担，百万级窗口时可能出现几十到几百毫秒的长尾（分析见「LOCAL 全量回收的尾延迟」），当前版本未做扫描预算或分片。
- 配置对象以全限定类名注册，宿主**不要**再对它开启 `@EnableConfigurationProperties` / `@ConfigurationPropertiesScan`：那会注册出第二个同类型 Bean，导致按类型注入歧义。组件会在启动阶段直接报错，而不是等到注入失败才发现。
- REDIS 模式下各规则共用一份 HMAC 密钥，密钥不可动态刷新，否则 Redis Key 整体漂移。
- REDIS 的真实集成测试缺失：当前只覆盖 Lua 返回协议解析与降级装饰器，尚未在真实 Redis 上验证脚本原子性、窗口边界、Key TTL 与 Cluster 同 Slot。补齐需要 Docker 环境（Testcontainers）。
- `idleTimeoutSeconds` 上限为 365 天（`RateLimiterConstants.MAX_TIME_SECONDS`），超出会在配置校验阶段直接失败；它只受换算上限约束，没有更严格的业务上限。
- `SubjectKey.ip()` 不负责 IPv6 文本标准化，`SubjectKey.phone()` 只校验 E.164 格式、不验证号码真实性，均需调用方保证。
