# jobb-shortlink｜短链接跳转模块设计

- 编号：05
- 版本：V1.0
- 模块：`backend/redirect`
- 状态：已确认轻量缓存一致性、故障降级等规则；保留 Redis 跳转映射缓存为建议方案（待确认是否取消）；统计 Redis 数据结构留待 06 文档确定。
- 关联：`02-auth-design.md`、`03-group-design.md`、`04-link-design.md`、`06-analytics-design.md`、`10-deployment-design.md`

## 1. 目标与范围

跳转服务负责解析短码、读取目标及有效状态、产生访问事件、返回 HTTP 重定向。它不执行多维度统计、不查询用户资料、不生成统计报表。

| 设计项 | V1 |
|---|---|
| HTTP 跳转 | 302，Cache-Control: no-store |
| 跳转元数据缓存 | Redis String（沿用先前确认的缓存架构；建议保留） |
| 缓存穿透 | 全局布隆过滤器 + 格式校验 + 限流 |
| 缓存击穿 | 短码级 Redisson 锁 + Double Check |
| 缓存雪崩 | TTL 抖动、并发限制、受控回源 |
| 缓存一致性 | Cache Aside + 同一短码锁 + 提交后立即删除、延时再次删除 + TTL |
| 缓存失效任务表 | 不引入 |
| 不存在的短码 | 不缓存空值 |
| Redis 故障 | 限流回源 MySQL，超限返回 503 |
| MQ 故障 | 优先保证跳转，允许少量统计缺失 |
| 本地映射缓存、CDN 重定向缓存 | 不引入 |
| 压测 | 当前阶段不设计 |

MySQL 是链接映射的事实来源，Redis 只是加速读取，不保存唯一副本。Redis 的统计 Key 与跳转 Key 分离；PV/UV/UIP 不进入跳转映射缓存，也不写入 short_link 表。两类 Redis 用途并不冲突。若后续决定取消映射缓存，应同时取消对应的双删、重建锁与 TTL 设计，改为每次合法访问直接查 MySQL。

## 2. HTTP 契约

| 请求 | 响应 |
|---|---|
| `GET /{shortCode}`，有效链接 | 302，Location 为数据库确认或缓存命中的目标 URL；产生一条访问事件 |
| `HEAD /{shortCode}`，有效链接 | 302，相同 Location；不产生统计事件，不设置访客 Cookie |
| 短码格式错误、不存在、停用、删除、过期 | 404，统一失效页面，不暴露内部状态 |
| 限流 | 429，可设置 Retry-After |
| 依赖异常且无法安全回源 | 503，可设置 Retry-After |
| 其他 HTTP 方法 | 405 |

固定公开短链域名由部署配置提供；校验入口 Host，禁止使用未验证 Host 构造链接或信任任意转发头。路由仅接受 `^[0-9A-Za-z]{8}$`，大小写敏感。管理端、静态资源和 OAuth 路径优先使用明确路由；与八位短码格式重叠的系统保留路径须明确禁止分配（如存在）。

示例：

```http
HTTP/1.1 302 Found
Location: https://example.com/article
Cache-Control: no-store
Referrer-Policy: no-referrer
```

301 或可缓存的 302 可能绕过服务端统计，故浏览器、反向代理、CDN 都不得缓存重定向。失效及错误响应也设置 `Cache-Control: no-store`。目标地址沿用 04 文档的 HTTP(S) 校验，拒绝控制字符，不拼接访客请求的 query 到原始 URL，不主动请求目标站点。匿名跳转使用单独安全匹配路径，不解析管理 JWT、不读取黑名单、不接受管理身份作为必要条件。

## 3. 跳转流程

```mermaid
flowchart TD
    A[匿名 GET 或 HEAD] --> B{格式及限流通过?}
    B -->|否| X[404 或 429]
    B -->|是| C{Redis 映射缓存}
    C -->|命中| H[校验状态和有效期]
    C -->|未命中| D{可信 Bloom 明确不存在?}
    D -->|是| Y[404]
    D -->|否或不可信| E[短码锁 有界等待]
    E -->|获取成功| F[二次检查缓存]
    F -->|仍未命中| G[查询 MySQL 主库并回填已有记录]
    F -->|命中| H
    G -->|存在| H
    G -->|不存在| Y
    E -->|超时| R[重查缓存或受控回源]
    C -->|Redis 异常| R
    R -->|可回源| H
    R -->|无法回源| Z[503]
    H -->|无效| Y
    H -->|有效 GET| I[采集原始事件 有界 MQ 投递]
    H -->|有效 HEAD| J[302]
    I --> J
```

图中受控回源仍须区分不存在（404）和数据库错误（503）。只有真实存在的记录可回填；锁未获得或 Redis 故障时的直接回源不写缓存。统计投递不在短码锁内执行。任何依赖超时必须有界。

## 4. Redis 缓存设计

### 4.1 Key 与 Value

```text
shortlink:redirect:{shortCode}
shortlink:lock:redirect:{shortCode}
shortlink:bloom:codes:v1
```

全局 Bloom Key 与 04 文档一致；统计 Key 在 06 文档使用独立前缀。映射缓存采用 String JSON，示例：

```json
{"linkId":"10086","targetUrl":"https://example.com/article","status":1,"expireAt":null}
```

状态沿用数据库：0 停用，1 启用，2 删除；过期动态计算。已停用、已删除、已过期记录可缓存真实状态（目标地址可省略，仅在不可能跳转时），区别于不存在的短码的空值缓存。解析失败、字段缺失或非法目标 URL 视为缓存不可用，受控回源，不使用坏值。

### 4.2 TTL

| 类型 | 建议初始值 |
|---|---|
| 永久有效 | 300 秒 + 0～60 秒均匀随机抖动 |
| 有效且指定过期时间 | min(常规 TTL, 到期剩余时间)，毫秒精度 |
| 已停用、已删除、已过期 | 60 秒 |
| 不存在短码 | 不缓存 |
| Bloom | 不过期，不允许普通缓存淘汰 |

每次读取都判断 `status == 1 && (expireAt == null || now < expireAt)`。缓存命中不续期；每次回填设置绝对有限 TTL。计算 TTL 时重新读取当前时间，已到期则按无效状态处理。TTL 不承担过期判断的唯一责任。

### 4.3 Bloom 信任与回源

先查映射缓存，未命中才查 Bloom。只有当前过滤器处于可信 READY 状态时，否定结果才可直接返回 404。初始化、重建、恢复、数据丢失或 Redis 不可用时跳过其否定判断。生命周期和维护屏障沿用 04 文档，包含所有历史短码。Bloom 为 true 不保证记录存在或有效。未提交创建、假阳性、已回滚创建均可能造成 DB 查无记录，直接返回 404，不写空缓存。异常来源须受回源限流保护。

## 5. 缓存重建与并发控制

1. 缓存未命中且未被 Bloom 拒绝，尝试获取短码级 RLock。
2. 获取锁后再次读取缓存；命中则直接使用，不重复查询。
3. 仍未命中时，从 MySQL 主库按唯一索引查询当前已提交记录。不得在先前已建立的陈旧事务快照内回源。
4. 真实记录存在则设置有限 TTL 回填；不存在不写缓存。释放锁后再执行事件投递与响应。
5. 获取锁超时先重查缓存；仍未命中且受控回源允许时直接查数据库，不回填，否则返回 503。

Redisson `tryLock(waitTime, unit)` 配合 watchdog 为建议实现，锁等待、Redis 调用和 DB 读取都有独立超时。仅持锁线程在 finally 释放自身锁。不得持锁调用 MQ 或休眠等待第二次删除。锁丢失后禁止继续回填（正常持锁检查并非与 Redis 写入原子，极端锁失效或进程暂停仍可能发生竞态；V1 不宣称 fencing 级强一致）。

```sql
SELECT id, target_url, status, expire_at
FROM short_link WHERE short_code = ? LIMIT 1;
```

使用现有 `uk_short_code`，不增加跳转路由表、不新增数据库表。

## 6. 缓存一致性：Cache Aside + 延迟双删

### 6.1 触发范围

| 管理操作 | 缓存处理 |
|---|---|
| 创建 | 事务提交后按短码锁预热，或删除缓存等待首次访问回填 |
| 修改目标、有效期、启用、停用、删除 | 提交后立即删除，延迟再次删除 |
| 修改名称、备注、分组迁移、删除分组 | 不处理映射缓存 |

推荐创建时直接在短码锁内读取最新已提交记录再预热，而不是把创建时的旧 DTO 写回 Redis。预热失败不回滚已提交的创建；Bloom 添加仍遵循 04 文档的提交前规则。

### 6.2 修改顺序

采用提交后双删变体，而非事务提交前删除：

```mermaid
sequenceDiagram
    participant A as 管理服务
    participant D as MySQL
    participant R as Redis
    participant S as 延迟调度器
    A->>D: 更新短链接并提交
    D-->>A: commit 成功
    A->>S: 注册延迟删除(独立于首次成功与否)
    A->>R: 获取短码锁并删除缓存
    A-->>A: 释放锁
    S->>R: 延时后获取同一短码锁并再次删除
    S-->>S: 释放锁
```

- 使用事务 afterCommit 或等效提交后回调；回滚不调度失效。
- 第一次删除尽快执行；第二次在提交后约 1 秒独立执行，建议按正常回源延迟和抖动调整。无论第一次删除成功、失败或锁超时，都安排第二次；不要在第一次失败时跳过调度。
- 两次删除都复用缓存重建的短码锁。操作仅 DEL，不根据旧事件写入旧值，重复执行天然幂等；多个管理请求并发时，较晚的删除最多导致额外回源，不会写回旧地址。
- 由进程内 `ScheduledExecutorService` 或 Spring TaskScheduler 实现，配合有界待执行任务许可和专用线程；不要在请求线程 `Thread.sleep`，不使用无界延迟任务堆积。批量修改可按短码去重，任务超限记录告警并由 TTL 兜底。
- 删除失败或锁获取超时记指标及日志；延迟任务异常可进行至多一次有界重试（建议间隔 1 秒），仍失败依赖 TTL。进程退出可能丢失未执行任务；不额外建设本地消息表、Canal 或事务消息。也不要求为低频管理操作额外依赖 RocketMQ 延迟消息。

### 6.3 语义与边界

同一短码锁在正常有效、回源读取最新提交数据时，协调旧值回填与缓存删除。提交前已开始的读可能读到旧值，但其正常锁内回填会被随后的删除清除。缓存命中不加锁，故提交到首次删除间以及 Redis/锁异常时仍可能短暂跳转旧地址。双删提供尽力而为的额外修复，不保证任意长暂停、Redis 恢复旧快照或进程宕机下立即一致。

首次删除失败仍返回数据库操作已提交的结果，不伪装为事务回滚。管理接口可返回同步状态 `pending` 或明确提示链接更新可能短暂延迟（具体响应与 04 文档接口保持兼容）。TTL 在正常有限缓存生命周期内兜底；最长通常为旧缓存剩余 TTL，但如果出现迟到旧回填、恢复旧快照等特殊情况，不能承诺严格上界。停用/删除也遵循最终一致性；若后续要求紧急封禁强一致，需独立方案。

## 7. 访问事件采集及 RocketMQ

### 7.1 事件契约

Topic: `shortlink-access-event`；消费者组建议 `shortlink-analytics-consumer`。事件以 linkId 为统计主键，不包含 groupId（分组统计按当前归属）。

```json
{
  "schemaVersion": 1,
  "eventId": "7dbf6cb0-3d09-48a1-888d-31c39a6a902b",
  "linkId": "10086",
  "visitorId": "opaque-random-visitor-id",
  "ip": "203.0.113.10",
  "userAgent": "Mozilla/5.0 ...",
  "referer": "https://example.com/",
  "accessTime": "2026-12-13T09:00:00Z"
}
```

- 每次有效 GET 生成唯一 eventId（UUID），发送重试保持同一 ID。访问时间为事件发生时间，UTC；统计时区由 06 统一定义。
- 只统计成功判断有效并准备返回 302 的 GET，不统计 HEAD、404、429、503；它衡量跳转请求，不证明访客到达目标站点。
- 原始 UA、Referer 有长度限制（建议分别 1024、2048 字符），Referer 移除敏感 query/fragment；缺失允许 null。IP 优先从连接来源解析，只有可信反向代理才能提供转发地址。IP 最小化采集、访问控制、脱敏及留存规则由 06 确定；不得写入普通日志。
- 访客 ID 建议为独立随机匿名 Cookie，Path=/，HttpOnly、Secure、SameSite=Lax，使用与管理会话不同的名称。缺失或格式无效则生成；允许拒绝 Cookie 时无法精确识别复访。建议有效期 30 天，最终规则由 06 确认。全站作用域支持跨链接访客去重。
- 不同步执行地域、设备、浏览器解析，不在跳转线程中做 PV INCR、UV SADD 或其他统计聚合；此类操作由消费者处理。

### 7.2 消息可靠性与降级

正常采用有限超时的 Broker 确认投递；生产者预算建议初始 100ms，具体按 RocketMQ 客户端配置及部署调整。重试不得突破总预算，不持有短码锁。发送失败或超时记录 eventId、错误类别、计数，不记录原始 IP/UA；仍返回有效 302，不使用无限重试，不同步写 MySQL 访问明细。Broker 可能在客户端超时后接收事件，因此消费者必须基于 eventId 幂等。V1 允许 MQ 不可用时产生统计缺失；不承诺零丢失。消费者 ACK、重试、DLQ、批量落库在 06 设计。

### 7.3 Redis 高频统计的预留方向（非本模块定稿）

| 结构 | 可能用途 |
|---|---|
| String INCR/INCRBY | PV 计数 |
| Hash HINCRBY | 按时间桶、浏览器、设备、地域等计数 |
| Set SADD/SCARD | 精确 UV/UIP（匿名身份口径） |
| HyperLogLog PFADD/PFCOUNT | 近似去重与跨桶合并 |
| ZSet ZINCRBY | 高频 IP 排行（可选） |

优先在 analytics 消费者中处理，而不是把多条 Redis 操作塞回跳转线程。MySQL 保留访问明细和持久统计。Redis 聚合方案与 MQ 重试之间需要解决事件去重、批次持久化、落库后确认、跨时间段 UV 去重、Redis 故障恢复和内存控制。禁止简单 `GET -> DB 累加 -> DEL` 作为可靠落库协议，也不能直接将每日 UV/UIP 相加。正式方案在 06 确认，本文件不新增统计 Key 契约。

## 8. 故障降级与资源保护

| 情况 | 处理 |
|---|---|
| Redis 映射查询失败 | 跳过缓存、Bloom 和 Redis 锁，受控查 MySQL，不写缓存 |
| Bloom 不可信但 Redis 可用 | 缓存正常使用，未命中受控回源 |
| Redis 锁超时 | 二次查缓存；否则受控回源，不回填，或 503 |
| MySQL 不可用 | 有效缓存仍可服务；无缓存返回 503，非 404 |
| MQ 故障 | 302 仍正常，记录统计缺失风险 |
| 回源限流或并发预算耗尽 | 503，拒绝无界回源 |
| 入口访问限流 | 429，拒绝异常流量 |
| Redis 恢复 | 验证 Bloom 完整性，必要时重建；恢复缓存服务前处理恢复快照的陈旧映射（可通过受控清空映射命名空间或版本切换） |

单机 V1 使用进程内令牌桶和信号量作为 Redis 故障时仍可工作的回源保护。多实例时每实例限额按数据库总预算分配；不依赖故障中的 Redis 做降级限流。建议初始配置见下一节，实际根据连接池和部署环境调节。正常缓存未命中同样适用 DB 回源保护，避免大量 Bloom 假阳性或历史无效码拖垮 DB。

## 9. 配置（建议初始值）

| 项 | 默认建议 |
|---|---|
| redirect.cache.ttl | 300s |
| redirect.cache.jitter | 60s |
| redirect.cache.inactive-ttl | 60s |
| redirect.cache.second-delete-delay | 1s |
| redirect.cache.delete-retry-max | 1（延时删除失败后的额外尝试） |
| redirect.cache.pending-delete-limit | 1000 |
| redirect.lock.wait-time | 100ms |
| redirect.redis.timeout | 100ms |
| redirect.db.query-timeout | 500ms（需 JDBC/驱动实际支持并校验） |
| redirect.db.max-concurrent | 8（每实例，预留管理连接） |
| redirect.db.rate-limit | 100/s（每实例） |
| redirect.mq.send-budget | 100ms |

上述均为设计初值，不是已验证的性能指标；不设置压测目标。数据库、Redis、MQ 的底层重试与超时须与应用总预算一致。

## 10. 代码组织与模块依赖

```text
redirect/
├── controller/RedirectController.java
├── service/RedirectService.java
├── cache/
│   ├── RedirectCacheService.java
│   ├── RedirectCacheInvalidator.java
│   └── DelayedInvalidationScheduler.java
├── producer/AccessEventProducer.java
├── visitor/VisitorIdentityResolver.java
├── protection/RedirectBacksourceGuard.java
├── repository/RedirectLookupRepository.java
├── config/RedirectProperties.java
└── model/
    ├── RedirectCache.java
    └── AccessEvent.java
```

`common` 提供 Bloom、Redis/Redisson 基础配置；`link` 管理事务成功后通过应用接口触发 invalidator；`redirect` 使用只读映射查询接口，不直接依赖 link 管理 Controller；`analytics` 依赖事件契约并消费，不被同步跳转服务调用。避免模块循环依赖；共享 DTO 可在 common 的明确契约包或模块公开 API 中维护。

## 11. 可观测性

记录跳转结果计数、耗时、缓存命中/未命中/异常、Bloom 拒绝/降级、DB 回源/拒绝/耗时、锁等待及超时、首次/延时删除失败和任务拒绝、MQ 投递成功/超时/失败。使用低基数标签，不以短码或访客 ID 作为指标标签。日志按需抽样，禁止记录 JWT、API Key、完整敏感目标 URL 或原始访客信息。功能设计不要求部署独立监控集群。

## 12. 功能验收（不含压测）

| 编号 | 场景 | 预期 |
|---|---|---|
| R01 | 合法启用永久链接、缓存命中 | 302，正确 Location，产生事件，无 DB 回源 |
| R02 | 合法链接缓存未命中 | 读取 DB 并回填，返回 302 |
| R03 | 非法短码 | 404，不查 DB |
| R04 | 可信 Bloom 否定 | 404，不查 DB |
| R05 | Bloom 假阳性且 DB 不存在 | 404，无空值缓存 |
| R06 | Bloom 非 READY | 不凭否定结果拒绝真实链接 |
| R07 | 并发同短码缓存重建 | 正常锁语义下二次检查避免重复回源 |
| R08 | 过期时间刚好到达 | 不跳转，不产生事件 |
| R09 | 停用或删除 | 缓存失效完成后 404，历史统计不删除 |
| R10 | 修改目标 | 首次删除或补偿生效后读取新目标 |
| R11 | 管理事务回滚 | 无失效任务，无错误新值 |
| R12 | 第一次删除失败 | 第二次仍被调度并尝试 |
| R13 | 第二次删除失败、进程重启 | 记录可观察异常，有限 TTL 兜底；不宣称立即一致 |
| R14 | 多次并发修改、延迟任务乱序 | 只删除，不回填旧 DTO |
| R15 | 修改分组/备注/名称 | 不失效跳转映射 |
| R16 | Redis 故障、DB 可用 | 限流内 302，超限 503 |
| R17 | DB 故障且缓存有效 | 302；无缓存则 503 |
| R18 | MQ 发送超时 | 仍 302，记录失败指标 |
| R19 | HEAD | 302，不发送访问事件 |
| R20 | 伪造转发 IP | 不信任非可信代理头 |
| R21 | 目标 URL 含控制字符 | 创建时拒绝；异常缓存不用于跳转 |
| R22 | 有效 302 | no-store，无浏览器或代理可缓存策略 |
| R23 | 缓存删除与旧回填竞态 | 正常同锁下旧回填最终被清除 |
| R24 | 调度器容量耗尽 | 不阻塞无界队列，告警，TTL 兜底 |

## 13. 参考与未决事项

- nageoffer/shortlink `main` 公开源码：[跳转服务](https://github.com/nageoffer/shortlink/blob/main/project/src/main/java/com/nageoffer/shortlink/project/service/impl/ShortLinkServiceImpl.java)、[统计生产者](https://github.com/nageoffer/shortlink/blob/main/project/src/main/java/com/nageoffer/shortlink/project/mq/producer/ShortLinkStatsSaveProducer.java)、[统计消费者](https://github.com/nageoffer/shortlink/blob/main/project/src/main/java/com/nageoffer/shortlink/project/mq/consumer/ShortLinkStatsSaveConsumer.java)。该分支用 Redis String 缓存映射、Set 做 UV/UIP 去重、Stream 传递事件，最终多维统计写 MySQL；不是将全部统计存入 Redis。
- [Redis HyperLogLog 文档](https://redis.io/docs/latest/data-types/probabilistic/hyperloglogs/)：支持近似基数与集合并集，不能当作精确去重。
- 已按用户决定删除缓存失效任务表，采用延迟双删及 TTL；保留短码级锁及 Redis 故障限流回源。
- Redis 映射缓存是否最终取消，尚有表述歧义；此版保留前序确认的仅 Redis 缓存架构，并说明替代路径。统计聚合结构、落库协议、保留期、访客口径及查询精度在 06 冻结。
- 调度方式、HTTP 错误统一、HEAD 口径、TTL 和超时初始值属于建议实现，尚未编码验证。
