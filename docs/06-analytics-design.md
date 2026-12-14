# jobb-shortlink｜高频访问数据统计模块设计

> 状态说明：本文早期版本中的 IP、UIP、GeoIP、地域、运营商及 IP 排行设计已取消。以 [当前已确认方案](00-current-decisions.md) 和当前源码、数据库迁移为准。业务访问 IP 不进入访问事件或持久化统计。

- 文档编号：06
- 版本：V1.0
- 模块：`backend/analytics`
- 状态：核心架构及简化方向已确认；本文将最后一轮优化方案纳入 V1，参数与接口细节待编码验证。
- 关联：`03-group-design.md`、`04-link-design.md`、`05-redirect-design.md`、后续 `07-export-design.md`、`08-mcp-design.md`、`09-frontend-design.md`。

## 1. 目标、范围与设计原则

面向普通并发访问，实现异步统计、精确去重、多维度查询和历史访问明细。统计与跳转解耦，采用 RocketMQ 5.x + Java 内存预聚合 + MySQL 批量事务，Redis 仅用于去重加速和短期查询缓存，不承担统计数据的唯一存储或定时落库职责。

| 功能 | V1 决策 |
|---|---|
| PV、UV、UIP | 支持；按匿名访客及 IP 标识精确去重 |
| 访问趋势 | 小时 PV、每日 PV/UV/UIP；小时 UV/UIP 按需查明细 |
| 时间分布 | 24 小时、星期分布（PV） |
| 地域 | 国家、省份、城市 |
| 环境 | 浏览器、操作系统、设备 |
| 网络 | 运营商、网络类型，无法识别时 Unknown |
| 来源 | Referer 域名、无来源信息 |
| 新老访客 | 按查询范围内首次访问日期判断，指标为 UV |
| 高频 IP | 脱敏 IP 及访问次数排行 |
| 访问明细 | 分页查询，支持后续异步导出 |
| 查询范围 | 单链接、当前分组、多链接渠道对比 |
| 机器访问 | 不识别、不区分，所有有效 GET 使用同一口径 |
| 消费可靠性 | 事务提交后 ACK，MQ 原生重试，业务事件级幂等 |
| 不做 | 独立消费消息表、事务消息、本地消息补偿、Redis 计数落库、自动对账、反作弊、自定义死信平台、分桶计数、分库分表、压测 |

设计重点是正常并发下减少不必要的数据库操作，而非追求极端故障下零丢失。MQ 不可用时仍优先跳转，允许部分统计缺失；统计准确性针对成功持久化的有效事件，不代表所有网络请求绝不丢失。

## 2. 统计口径

### 2.1 指标与有效事件

- PV：成功判定链接有效并准备返回 302 的 GET 事件数；不是目标网站的页面实际加载次数。
- UV：查询范围内不同 `visitor_id` 的数量；代表匿名浏览器访客，不等价于自然人。更换设备、删除或拒绝 Cookie 均会影响访客识别。
- UIP：查询范围内不同有效 `ip_hash` 的数量；IP 无法识别时不计入 UIP，仍计入 PV、UV。
- 同一 event_id 只计一次 PV；不同 event_id 即使来自同一访客，也应各计一次 PV。
- HEAD、无效短码、已停用/过期/删除链接、限流和错误响应不产生事件。机器访问不做额外过滤。
- 已在有效跳转时产生的事件，即使消费时链接已停用、删除或迁移，仍按原 link_id 处理。

### 2.2 时间

原始时间统一 UTC，MySQL DATETIME(3) 按 UTC 写入读取；应用、连接时区明确配置。业务统计时区暂定 Asia/Shanghai。按事件 accessTime 转换 stat_date、stat_hour，不按消费时间计数，迟到事件可直接更新历史日期。

| 范围 | 粒度 |
|---|---|
| 今日 / 昨日 | 小时 |
| 最近 7 天 / 30 天 | 天，包含今天 |
| 自定义日期 | 天（单日可按小时） |
| 累计 | 天，长范围可以按月汇总 PV |

日期参数 startDate、endDate 都含当天，数据库实际范围为 [startDate 当日零点, endDate 次日零点)，先按统计时区转 UTC。V1 自定义日期按自然日，不支持任意分钟截断。今日与累计只代表已成功入库数据。

日 UV/UIP 不可跨日期或跨链接直接 SUM。每日趋势每个点独立去重；区间总 UV/UIP 按整个区间去重，两者可能不相等。

### 2.3 分组与链接

始终以 link_id 持久化；查询分组时，以当前分组成员为准，包括已逻辑删除的链接的历史数据。普通列表不展示已删除链接，统计查询允许访问本人已删除链接。迁移不修改任何历史记录。分组删除时，包括已删除的链接一起迁往默认分组。查询不使用消息中的 group_id。

### 2.4 新老访客及来源

新访客：当前选定链接集合中，第一次有效访问日期位于查询区间内的访客。老访客：查询区间内出现且此前已经访问该链接集合的访客。两者按去重访客数计算。不同链接集合的结果可能不同；迟到事件可能修正历史分类。来源缺失记 DIRECT（无来源信息，不能证明用户手输网址）；非空且可解析的 HTTP(S) Referer 提取规范化域名；不可解析记 UNKNOWN。不将任意 URL 查询参数当作渠道标签；显式渠道以链接名称表示。

## 3. 系统架构

```mermaid
flowchart TD
    A[有效短链 GET] --> B[Redis 跳转缓存与原始事件采集]
    B --> C[RocketMQ 有界投递]
    C --> D[302 跳转]
    C --> E[SimpleConsumer 独立批次缓冲]
    E --> F[Java 批内事件去重]
    F --> G[Redis Hash 批量消费标记查询]
    G --> H[IP UA 来源解析与批内复用]
    H --> I[Redis Set 批量 UV 预判]
    I --> J[MySQL 事务: 明细去重 实际新增识别 统计聚合]
    J --> K[提交后 Redis 标记回填与 ACK]
    J --> L[统计查询服务]
    L --> M[Redis 短 TTL 查询缓存]
    M --> N[Web / MCP]
    L --> O[Export 按明细游标查询]
```

Redis 查重只是一种正向缓存优化：命中代表已提交；未命中不证明不存在。MySQL 是明细及统计的事实来源。不存在统计 Redis → MySQL 的同步任务，也不在 redirect 模块执行 SADD、INCR、IP/UA 解析或聚合。所有缓存 Key 与跳转缓存隔离。

## 4. 事件契约及采集

与 05 文档保持一致，Topic `shortlink-access-event`，Consumer Group 统一为 `shortlink-analytics-consumer`（替代讨论中出现的其他组名）。

```json
{
  "schemaVersion": 1,
  "eventId": "7dbf6cb0-3d09-48a1-888d-31c39a6a902b",
  "linkId": "10086",
  "visitorId": "af71984e-a9b5-4acf-aeea-c50930bda7b1",
  "ip": "203.0.113.10",
  "userAgent": "Mozilla/5.0 ...",
  "referer": "https://github.com/",
  "accessTime": "2026-12-13T09:00:00Z"
}
```

- eventId：UUID，每次有效访问生成；发送重试保持不变，不使用 RocketMQ Message ID 代替。visitorId：独立 UUID Cookie，平台全站统一，与登录用户无关。
- 建议 Cookie 名 `jobb_visitor`，Path=/、Secure、HttpOnly、SameSite=Lax；有效期暂定 365 天（06 优先于 05 中 30 天的候选值）。缺失或非法时生成新 UUID。不能保证禁用 Cookie 的用户复访去重。
- IP 由可信代理链取得；不信任用户任意提交的 X-Forwarded-For。IPv4、IPv6 先标准化（IPv4-mapped IPv6 统一），无有效 IP 则置空。
- UA 最大 1024 字符；Referer 最大 2048 字符，去除 query、fragment、userinfo；长期明细仅保留规范化来源，不保留完整原始 URL。
- 事件入队前对原始字段限制长度，不记录原始 IP、UA 到应用日志。Broker 应限制访问和保留期，原始 IP 仅用于短期消费，解析后不原样落库。
- 延续 05：有界同步投递等待 Broker 确认，建议总预算 100ms（配置项而非性能承诺）；超时允许正常跳转。统计消费者异步执行。

## 5. 批量消费设计

### 5.1 客户端与参数

RocketMQ 5.x Java gRPC SDK SimpleConsumer（部署 RocketMQ 5.x Proxy/兼容接入端点）；主动 receive、手动 ack。使用普通消息，不要求顺序消息和事务消息。

| 参数 | 建议初值 |
|---|---|
| 应用批次上限 | 500 条 |
| 单次 receive 上限 | 32 条，按所选 SDK/Broker 限制调整 |
| 批次聚合等待 | 首条消息进入起最多约 1 秒 |
| 工作线程 | 4 个，每个线程独立缓冲、独立事务 |
| 接收长轮询等待 | 200ms 目标值，按客户端支持范围配置 |
| 消息不可见时间 | 60 秒 |
| 重试 | MQ 原生重试策略，最大次数使用部署配置 |
| 数据库事务 | 有限超时，死锁/锁超时可有限重试 |

500 条为应用层批次，不等于一次 receive 数量。每个线程分次拉取直到数量阈值或时间阈值到达。首条消息之后使用短等待或剩余时间控制，实际时间误差受 SDK 网络阻塞影响，不承诺硬实时 1 秒。不可见时间覆盖收集、处理、ACK；正常处理时间控制在该时限内。必要时按 SDK 延长，不提前 ACK。

### 5.2 工作循环及线程隔离

每个 worker 拥有自己的 List、HashMap、HashSet，最多一批未处理缓冲（总缓冲约 4×500，不含 SDK 内部资源）。不使用全局共享 List，不增加全局 synchronized 聚合锁，不在数据库事务外无限堆积事件。

```text
while running:
    receive up to limit; accumulate until size >= 500 or elapsed >= 1s
    validate + group duplicate event IDs, retain every original receipt
    find Redis committed-event cache hits; ACK those receipts
    parse remaining unique events and reuse per-batch IP/UA results
    batch lookup UV cache outside transaction
    execute transactional batch with fresh ingest_batch_id
    after commit: best-effort fill Redis; ACK all corresponding receipts
    on failure: rollback, do not ACK unresolved valid receipts
```

同一批内重复 eventId 只处理一次，但必须保留对应的所有 MessageView/receipt，成功后逐一确认；不能因为 Java 去重而漏 ACK。不同批次/线程可出现同一 eventId，最终由唯一索引处理。ACK 某条失败不影响已提交数据，等待重投。

消息校验与解析在事务外，非法 schema/UUID/linkId 等记录错误类别，交由 MQ 原生重试/死信机制，不阻塞正常消息批次。不额外建立异常消息数据库表或管理平台。停止消费时先停止拉取，再有界等待当前批次完成；未确认消息仍由 MQ 处理。

## 6. Redis 数据结构与批量操作

### 6.1 Key 契约

| Key | 结构 | 内容 | 建议 TTL |
|---|---|---|---|
| `shortlink:mq:consumed:{yyyyMMdd}` | Hash | Field=eventId, Value=1（仅已提交） | 7 天 |
| `shortlink:stats:uv:{linkId}:{yyyyMMdd}` | Set | 已持久化的 visitorId | 3 天 |
| `shortlink:analytics:query:{userId}:{queryHash}` | String JSON | 已提交统计查询结果 | 10–60 秒 |

日期按事件的业务日期，而不是重试日期。前两类 Key 采用固定日桶到期：业务日结束后加相应 TTL，不在每次访问时滑动续期；已超过缓存时窗的迟到事件直接使用 MySQL，不重建过期日桶。新增成员与设置绝对过期时间可使用小 Lua 脚本或 Redis 事务组合，避免产生无 TTL Key。Hash 不依赖 Redis 7.4 字段级 TTL。普通日桶规模可控时先不分片；缓存是可丢弃数据，不做强制预热。

### 6.2 三级过滤及 Pipeline

1. Java HashMap/HashSet：按 eventId 去重；按 `(link_id, stat_date, visitor_id)` 去重访客候选；按 `(link_id, stat_date, ip_hash)` 归并 IP 的访问次数。
2. Redis Hash：按事件日期分组 HMGET，已消费命中跳过事件；未命中保留给 MySQL。
3. Redis Set：按链接、日期分组 SMISMEMBER，已持久化的 UV 记录可跳过插入；未命中必须尝试数据库唯一键去重。
4. MySQL：跨线程/跨批次最终去重，Redis 回填必须在事务成功之后执行。

多个 Key 用 Pipeline 合并请求；回填使用多字段 HSET 和多成员 SADD。Pipeline 只减少网络往返，不保证原子性。Redis 建议 6.2+（支持 SMISMEMBER），可用 Spring Data Redis；若驱动接口不支持则 Pipeline SISMEMBER。

不使用 Redis UIP Set：IP 次数排行要求重复 IP 仍更新访问次数，直接按 IP 批量 UPSERT 更简单。也不使用 HyperLogLog，因为 V1 采用精确标识去重。

### 6.3 正向缓存的约束

只有数据库已提交的事实才允许写入消费 Hash/UV Set。Redis 命中可直接跳过相应事件/访客插入；未命中不代表新事件/新访客。缓存失效、回填失败或普通 Redis 超时只影响加速效果，不影响最终准确性；降级到数据库。缓存更新失败后仍可 ACK 已成功提交的消息。

Redis UV 预查在事务外，只使用命中的正向结果；事务内须重新基于真正新增的事件构造候选，不能对已重复的事件回填错误标记。可回填本事务已新增或已由数据库确认存在的 UV 记录。正常业务中访问明细及日访客记录不删除；若以后引入数据清理/重建，必须先协调相应缓存失效，禁止缓存命中绕过已不存在的事实。

## 7. 数据解析及内存预聚合

| 字段 | 实现 |
|---|---|
| IP 位置 | 本地离线 IP 数据库；供应商/数据文件后续选型 |
| IP 标识 | HMAC-SHA256(规范化 IP, 服务端密钥)，BINARY(32) |
| IP 展示 | IPv4 掩码，例如 203.0.113.*；IPv6 保留有限前缀 |
| 设备、浏览器、OS | 本地 UA 解析库，解析至固定类别/家族，不细分版本 |
| 网络、运营商 | 离线数据库可提供时使用；否则 Unknown |
| 来源 | 规范化 HTTP(S) Referer 主机名，不保存敏感查询参数 |
| 无法识别 | UNKNOWN / NULL（IP 标识为空不计 UIP） |

HMAC 密钥放部署环境，不进入源码；同一统计范围内使用同一稳定密钥，避免不同日期/链接无法去重。V1 不设计密钥轮换后的历史 IP 重新识别。IP 掩码与 HMAC 属于降低暴露风险的措施，不等同于完全匿名。避免把原始 UA、IP 写入普通日志。批次内相同 IP/UA 只解析一次，使用普通 HashMap；暂不引入 Caffeine，后续存在需求再增加有界本地解析缓存。

聚合结构示例（实际实现可使用 record）：

```java
record DailyKey(long linkId, LocalDate date) {}
record HourKey(long linkId, LocalDate date, int hour) {}
record DimensionKey(long linkId, LocalDate date, String type, String value) {}
record VisitorKey(long linkId, LocalDate date, UUID visitorId) {}
record IpKey(long linkId, LocalDate date, String ipHash) {}
```

IP Key 在 Java 使用稳定的十六进制字符串或具有内容相等语义的值对象，禁止直接以 byte[] 默认 equals/hashCode 作为 HashMap 键。统计日期取 accessTime。按实际新增事件对小时 PV、每日 PV 和各维度 PV 进行 `merge(key, 1L, Long::sum)`；UV/UIP 增量以实际新增日去重记录为准。IP 访问次数按 IP Key 归并后累加。每个批次独立内存结构，计数使用 long。

维度类型采用固定枚举 COUNTRY、PROVINCE、CITY、BROWSER、OS、DEVICE、CARRIER、NETWORK、SOURCE；每类仅保留一个规范值，缺失为 UNKNOWN。地域键包含必要的上级地理标识避免同名城市合并；规范来源域名最大 253 字符，其他维度也限制为 255 字符。维度 PV 之间有交叉，不跨类型求总量。

## 8. 数据库设计

采用 MySQL 8.0.19+、InnoDB。以下为建议建表 SQL，尚未执行迁移。共六张表；不在 short_link、link_group 保存高频统计计数，不创建独立 MQ 消费表。所有统计记录以稳定 link_id 关联逻辑保留的链接。为减少热写路径对业务元数据行的耦合，统计表暂不配置外键；应用校验 linkId 存在（包含逻辑删除记录），查询统一通过归属校验限制访问。禁止物理删除仍有统计数据的链接。

### 8.1 原始访问明细

```sql
CREATE TABLE link_access_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_id BINARY(16) NOT NULL,
    ingest_batch_id BINARY(16) NOT NULL,
    link_id BIGINT NOT NULL,
    visitor_id BINARY(16) NOT NULL,
    ip_hash BINARY(32) NULL,
    ip_masked VARCHAR(64) NULL,
    country VARCHAR(128) NOT NULL,
    province VARCHAR(128) NOT NULL,
    city VARCHAR(128) NOT NULL,
    browser VARCHAR(64) NOT NULL,
    os VARCHAR(64) NOT NULL,
    device VARCHAR(32) NOT NULL,
    carrier VARCHAR(128) NOT NULL,
    network VARCHAR(64) NOT NULL,
    source_domain VARCHAR(253) NOT NULL,
    user_agent VARCHAR(1024) NULL,
    access_time DATETIME(3) NOT NULL COMMENT 'UTC',
    stat_date DATE NOT NULL COMMENT 'business timezone',
    stat_hour TINYINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_link_access (link_id, access_time, id),
    KEY idx_ingest_batch (ingest_batch_id),
    CONSTRAINT chk_log_hour CHECK (stat_hour BETWEEN 0 AND 23)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

UUID 统一转换为 16 字节（同一编码约定）；访客 ID、事件 ID 均采用该规则。API 输出字符串，不暴露原始二进制字段、内部批次标识或 HMAC。UA 可按展示需求保留截断值，不公开原始 IP。

### 8.2 小时统计、每日统计

```sql
CREATE TABLE link_stats_hourly (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    stat_hour TINYINT UNSIGNED NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date, stat_hour),
    CONSTRAINT chk_stats_hour CHECK (stat_hour BETWEEN 0 AND 23)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_stats_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    uv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    uip BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

小时表只持久化 PV，日表保存基础三项指标。小时 UV/UIP 可按单日明细分组 DISTINCT 按需计算，V1 不创建小时访客表。

### 8.3 统一多维统计

```sql
CREATE TABLE link_dimension_stats (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    dimension_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dimension_value VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (link_id, stat_date, dimension_type, dimension_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

每类维度按 PV 聚合，不提供逐维度 UV/UIP（如未来有需求，使用原始明细或新增专用聚合）。地域展示标签由规范值映射。不同日期可以按维度值累加。

### 8.4 每日访客及 IP 去重记录

```sql
CREATE TABLE link_visitor_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    visitor_id BINARY(16) NOT NULL,
    first_batch_id BINARY(16) NOT NULL,
    PRIMARY KEY (link_id, stat_date, visitor_id),
    KEY idx_visitor_batch (first_batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE link_ip_daily (
    link_id BIGINT NOT NULL,
    stat_date DATE NOT NULL,
    ip_hash BINARY(32) NOT NULL,
    ip_masked VARCHAR(64) NOT NULL,
    pv BIGINT UNSIGNED NOT NULL DEFAULT 0,
    first_batch_id BINARY(16) NOT NULL,
    PRIMARY KEY (link_id, stat_date, ip_hash),
    KEY idx_ip_batch (first_batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

first_batch_id 只在首次 INSERT 时写入，不因重复访客或 IP 更新。访客表不保存访问次数；IP 表同时维护访问次数及每日去重事实，避免单独维护 IP 排行表。跨日/跨链接 UV/UIP 使用这些表计算；大范围查询成本仍与独立记录规模有关，暂不加额外索引或 OLAP 组件，后续根据查询计划调整。

## 9. 消费幂等与批量事务（实现核心）

### 9.1 事务边界

事务外：批次事件去重、Redis 查询、数据解析、初步候选集合。事务内：实际新增明细识别、日访客和 IP 记录写入、实际新增 UV/UIP 识别、聚合统计更新。事务提交后：Redis 回填、ACK。

建议由独立 Spring Service 暴露事务方法，由 worker 通过代理调用，避免同类自调用导致 @Transactional 失效。事务方法返回后才执行缓存回填、ACK；不要在事务方法内部提前 ACK。建议 READ COMMITTED，避免使用事务前的旧快照判断新增。所有表由同一数据源和事务管理器管理。

### 9.2 使用批次标识而非独立消息表

每次事务尝试都新生成一个 UUID batchId，包括死锁后的事务重试、MQ 重投。绝不能复用上次已经可能提交的批次标识。采用多行 INSERT ... ON DUPLICATE KEY UPDATE 的无变化更新分支，不覆盖已存在事件的批次标识，也不使用 INSERT IGNORE 吞掉其他数据错误。

以下为 SQL 语义示例；省略了其他非空字段，实际 MyBatis XML 必须列出 8.1 的必填字段。

```sql
-- 重复 event_id 保留旧记录与旧 batchId；不使用客户端 affected rows 推断新增集合
INSERT INTO link_access_log (event_id, ingest_batch_id, link_id, ...)
VALUES (...), (...)
ON DUPLICATE KEY UPDATE event_id = link_access_log.event_id;

SELECT * FROM link_access_log WHERE ingest_batch_id = :batchId;
```

由于唯一索引并发控制，两个消费者同时插入同一 eventId，只有实际插入者的批次能查到对应记录。另一方不参与此次聚合；若第一方回滚，另一方可实际插入。批次标识仅用于识别本事务新增集合，不是外部业务幂等键。数据库写入时应按 eventId 排序；多行 SQL 可分块但属于同一事务。批次 ID 不需要单独维护状态或过期任务。

### 9.3 每日 UV 的精确增量

仅对本次实际新增的明细，提取去重后的 `(link_id, stat_date, visitor_id)`。Redis Set 已确认存在的记录跳过 INSERT，剩余候选按主键排序后批量写入：

```sql
INSERT INTO link_visitor_daily (link_id, stat_date, visitor_id, first_batch_id)
VALUES (...), (...)
ON DUPLICATE KEY UPDATE visitor_id = link_visitor_daily.visitor_id;

SELECT link_id, stat_date, COUNT(*) AS uv_delta
FROM link_visitor_daily
WHERE first_batch_id = :batchId
GROUP BY link_id, stat_date;
```

同一访客在两个并行批次同时 Redis 未命中时，MySQL 联合主键仍保证只有一条日访客记录插入成功，UV 只增加一次。缓存命中的访客不再次写表，但本次每个有效访问均计 PV。提交后可将已确认存在的候选写入 Set。

### 9.4 UIP 和 IP 排行

仅对实际新增事件中有效 IP 进行 HashMap 归并，按 `(link_id, stat_date, ip_hash)` 排序，然后批量 UPSERT。首批标识不覆盖：

```sql
INSERT INTO link_ip_daily
    (link_id, stat_date, ip_hash, ip_masked, pv, first_batch_id)
VALUES (...), (...) AS incoming
ON DUPLICATE KEY UPDATE pv = link_ip_daily.pv + incoming.pv;

SELECT link_id, stat_date, COUNT(*) AS uip_delta
FROM link_ip_daily
WHERE first_batch_id = :batchId
GROUP BY link_id, stat_date;
```

相同 IP 的不同访问仍增加 IP PV；仅首次日记录增加 UIP。不需要 Redis UIP Set，也不以 affected rows 计算 UIP。

### 9.5 批量更新统计表

以实际新增明细计算小时、每日和各维度 PV，以查询到的新增日访客/IP 数量填充每日 UV/UIP。对每日行执行原子增量 SQL：

```sql
INSERT INTO link_stats_daily (link_id, stat_date, pv, uv, uip)
VALUES (...), (...) AS incoming
ON DUPLICATE KEY UPDATE
    pv = link_stats_daily.pv + incoming.pv,
    uv = link_stats_daily.uv + incoming.uv,
    uip = link_stats_daily.uip + incoming.uip;
```

小时和维度表同理，采用多行 UPSERT，而非 SELECT 当前值、Java 计算、UPDATE 覆盖。每批按各表主键顺序排序；统一执行顺序：明细 → 访客 → IP → 小时 → 每日 → 维度。事务内禁止访问 Redis、外部接口或执行耗时解析。初始每条多行 SQL 建议 100–200 行，视字段大小和 max_allowed_packet 配置分块；仍由同一事务提交，避免部分写入。

### 9.6 完整处理伪代码

```text
prepareBatch(receipts)                       # 事务外：校验、事件去重、缓存预查及解析
ackPreviouslyCommittedCacheHits()
transaction(newBatchId):
    insertLogsWithoutOverwritingExistingBatchId()
    newEvents = findLogsByBatchId()
    if newEvents is empty: return committedEventIds
    newVisitors = distinctVisitors(newEvents) minus confirmedUvCacheHits
    upsertVisitorKeys(newVisitors, batchId)
    uvDelta = countNewVisitorKeys(batchId)
    ipCounts = aggregateIpCounts(newEvents)
    upsertIpCounts(ipCounts, batchId)
    uipDelta = countNewIpKeys(batchId)
    aggregatePv(newEvents)
    upsertHourlyDailyAndDimensions(pv, uvDelta, uipDelta)
    return committedEventIds, confirmedVisitorKeys
# 确认事务已提交后（包括被数据库识别为重复的事件）
bestEffortFillRedisCommittedEventHashAndUvSets()
ackAllCorrespondingReceipts()
```

所有符合契约且已经存在于明细表的重复事件，都可在事务成功后回填消费 Hash 并 ACK。发生数据库死锁、锁等待超时等，先回滚整个事务再有限重试（建议最多额外 1 次）；仍失败交给 MQ 原生重试。不要在半成功的事务中继续执行。任何异常导致回滚时不能写成功缓存。缓存异常不阻断已提交消息的 ACK。

### 9.7 并发示例

| 事件 | 访客 | IP | 处理 |
|---|---|---|---|
| E1 | V1 | P1 | 新事件 |
| E1（重投） | V1 | P1 | 重复事件，跳过 |
| E2 | V1 | P1 | 新事件、重复访客/IP |
| E3 | V2 | P1 | 新事件、新访客、重复 IP |

同链接同日从空数据开始，结果：PV=3，UV=2，UIP=1，P1 访问次数=3。无论同批处理还是并发批次处理，结果应相同。统计只依赖已提交事实，不使用额外分布式锁。

## 10. 正常并发优化及取舍

| 优化 | V1 |
|---|---|
| 数量与时间双阈值 | 采用 |
| 独立 worker 缓冲区 | 采用 |
| Java 批次内部去重 | 采用 |
| Redis HMGET / SMISMEMBER / Pipeline | 采用 |
| Redis 消费 Hash、UV Set | 采用，仅正向已提交缓存 |
| HashMap 多维预聚合 | 采用 |
| MySQL 多行 INSERT / UPSERT | 采用 |
| 固定主键顺序、短事务 | 采用 |
| 批次内 IP/UA 解析复用 | 采用 |
| Redis 查询缓存 | 采用，短 TTL |
| Caffeine 解析缓存 | 暂缓 |
| 热点统计分桶、分区、分库分表 | 暂缓 |
| Redis UIP Set、HyperLogLog | 不引入 |

例如同一小时收到 500 个新事件，分属 A/B/C 三个链接，分别 400/80/20 条，则小时 PV 由逐事件 500 次计数行更新归并为 3 次计数行更新。500 条明细仍需保存；访客与 IP 更新次数取决于真实数据分布。此为理论示例，不是实际压测或整体吞吐提升结论。

Redis 去重缓存主要在近期重复访问或消息重投时减少数据库候选写入，低命中率下也会有额外网络成本，因此保留可配置开关，关闭时使用相同 MySQL 正确性路径。消费线程数与数据库连接池容量协调，避免并发事务挤占管理请求和导出资源；不为普通并发引入复杂调度系统。

## 11. 统计查询与缓存

### 11.1 查询方式

| 查询 | 数据来源与算法 |
|---|---|
| 单链接单日总览 | link_stats_daily |
| 多日/多链接总 PV | SUM(日 PV) |
| 多日/多链接总 UV/UIP | 日访客/IP 表 COUNT(DISTINCT 标识) |
| 小时 PV | 小时表按 stat_hour 聚合 |
| 小时 UV/UIP（按需） | 单日明细按小时 COUNT(DISTINCT 标识) |
| 每日趋势 | PV 按日 SUM；多个链接的 UV/UIP 按日 DISTINCT |
| 24 小时/星期分布 | 小时表/日表按小时或星期 SUM(PV) |
| 地域/设备/来源等 | 维度表按 dimension_type/value SUM(PV) |
| IP 排行 | 日 IP 表按 ip_hash SUM(pv)，排序后取 Top N |
| 新老访客 | 日访客表按 visitor_id 求选定链接范围内 MIN(stat_date)，只纳入查询区间出现的访客 |
| 明细 | link_access_log 游标分页 |
| 渠道对比 | 按每个链接分别计算，区间总 UV 不由渠道 UV 相加 |

所有查询先根据认证上下文校验 linkId/groupId/compare IDs 归属；分组使用当前成员（包括逻辑删除记录）；禁止接受客户端指定 userId 作为归属依据。多个指标组成同一总览时，可用只读事务一致性快照，避免一次响应内部跨批次变化；不同 HTTP 图表请求之间允许有短时差异。

跨日单链接 UV 示例：

```sql
SELECT COUNT(DISTINCT visitor_id)
FROM link_visitor_daily
WHERE link_id = :authorizedLinkId
  AND stat_date BETWEEN :startDate AND :endDate;
```

分组范围使用已校验用户和 group_id 的 short_link JOIN 或同一读取快照取得的成员集合，不对超大 ID 集合生成无限长度 IN。统计查询不扫描访问明细以计算普通 PV、维度分布。新老访客和累计精确 UV 查询成本可能较高，V1 接受有界查询及短缓存，不承诺任意历史范围恒定低延迟。

### 11.2 Redis 查询缓存

仅缓存 Web/MCP 的已提交统计结果。QueryHash 包含标准化查询类型、日期、粒度、排序、Top N、链接范围等参数；分组查询须在校验当前归属后纳入当前成员集合的稳定摘要（按 ID 排序）或等价版本，避免迁移后使用旧范围。大分组成员解析成本后续按需要优化；不缓存访问明细和导出。

| 查询 | 建议 TTL |
|---|---|
| 今日 | 10 秒 |
| 最近 7 天 | 30 秒 |
| 最近 30 天、历史或累计 | 60 秒 |

不在每条访问事件入库后主动清除所有查询缓存。手动刷新允许绕过查询缓存、重新读取已提交数据，仍不保证尚未消费的消息已入库；返回 generatedAt（结果生成时间，不是完整性水位）。Redis 故障时直接受控查 MySQL。不同用户不得共享统计缓存。

### 11.3 访问明细及导出基础

明细默认按 `(access_time DESC, id DESC)` 排序，游标记录上页最后一条的 access_time 和 id，以及查询条件指纹。下一页使用组合范围条件，避免 OFFSET 深分页：

```sql
SELECT ... FROM link_access_log
WHERE link_id = :authorizedLinkId
  AND access_time >= :startUtc AND access_time < :endUtc
  AND (access_time < :lastTime OR (access_time = :lastTime AND id < :lastId))
ORDER BY access_time DESC, id DESC
LIMIT :pageSizePlusOne;
```

首屏省略游标条件；分页上限建议 100，默认 20。分组明细需要 JOIN 当前成员并按相同全局排序，不能简单拼接各链接页；按查询计划调整实现。游标是分页位置，不承诺跨请求固定快照；迟到事件可能在刷新后才可见。导出模块在创建任务时确定授权范围、成员和时间边界，后续文档设计一致性及文件生命周期，不能仅靠普通分页游标声称严格快照。

历史明细暂按长期保留设计，不设自动清理（沿用前序推荐，尚未单独确认保留期限）；需根据实际存储与隐私要求决定生产保留期、删除机制及同步清理规则。未引入额外归档服务。任何将来清理都需考虑 event_id 幂等窗口和访客统计语义；原始 IP 不长期保存。

## 12. 接口契约

Web 与 MCP 统一复用 AnalyticsQueryService，导出调用同一范围校验及明细查询能力。统一管理 API 认证，不允许匿名统计查询。

| 方法 | 路径 | 返回 |
|---|---|---|
| GET | /api/analytics/overview | pv, uv, uip, generatedAt |
| GET | /api/analytics/trend | 按小时/天/月的时间序列；小时 UV/UIP 按需 |
| GET | /api/analytics/distribution | dimensionType、分布列表及 PV |
| GET | /api/analytics/ip-rank | maskedIp、pv、rank |
| GET | /api/analytics/visitors | newUv, returningUv, totalUv |
| GET | /api/analytics/logs | records, nextCursor, hasMore |
| POST | /api/analytics/compare | 各链接独立指标与趋势摘要 |

共同参数：scopeType=LINK/GROUP，scopeId，range=TODAY/YESTERDAY/LAST_7_DAYS/LAST_30_DAYS/ALL/CUSTOM；CUSTOM 必须提供 startDate/endDate。compare 使用 linkIds 数组（建议 2–20 个且不重复），同一时间范围。空分组或无数据返回零及空列表；趋势按范围补零（累计长范围合理限制输出点数）。pageSize、topN、维度枚举、日期合法性必须校验。refresh=true 可绕过短缓存；仍经过鉴权、基础限流。

总览示例：

```http
GET /api/analytics/overview?scopeType=LINK&scopeId=10086&range=TODAY
```

```json
{
  "data": {
    "pv": 12856,
    "uv": 8260,
    "uip": 7192,
    "timezone": "Asia/Shanghai",
    "startDate": "2026-12-13",
    "endDate": "2026-12-13",
    "generatedAt": "2026-12-13T09:00:00Z"
  }
}
```

示例数据仅说明契约。所有 ID 在 JSON 中使用字符串；计数以 long 为服务端类型，超出前端安全整数范围时须按约定序列化。资源不属于当前用户返回 404，未认证 401，参数不合法 400，受控限流 429，依赖不可用 503。接口响应外壳及错误码命名后续总体文档统一。

## 13. 模块组织

```text
analytics/
├── consumer/
│   ├── AccessEventConsumer
│   └── BatchConsumerWorker
├── service/
│   ├── AnalyticsIngestService
│   └── AnalyticsQueryService
├── dedup/
│   ├── ConsumedEventCache
│   └── VisitorDedupCache
├── parser/
│   ├── IpResolver
│   ├── UserAgentResolver
│   └── RefererResolver
├── aggregate/
│   └── BatchStatsAggregator
├── cache/
│   └── AnalyticsQueryCache
├── repository/
│   ├── AccessLogRepository
│   ├── HourlyStatsRepository
│   ├── DailyStatsRepository
│   ├── DimensionStatsRepository
│   ├── DailyVisitorRepository
│   └── DailyIpRepository
├── controller/
│   └── AnalyticsController
├── model/
├── dto/
└── config/
```

逻辑包示意，不独立拆分微服务或 Maven 工程。AccessEvent 共享契约由 common 或明确的跨模块接口提供。数据库实体和 SQL 映射集中维护，Web/MCP 不直接访问统计表。

## 14. 基本异常处理与可观测性

| 场景 | V1 处理 |
|---|---|
| MQ 投递超时 | 记录失败计数，保持跳转可用 |
| 重复消息 | Java/Redis 快速过滤，数据库唯一键兜底 |
| Redis 缓存不可用 | 跳过优化，按数据库路径处理 |
| 并发首次访客 | 唯一主键控制，只增加一次日 UV |
| MySQL 事务失败 | 整体回滚，未 ACK 消息由 MQ 重试 |
| 普通数据库死锁 | 有限事务重试，仍失败交给 MQ |
| IP/UA 无法解析 | UNKNOWN，继续统计 |
| 已过期/删除链接的迟到事件 | 按原 link_id 与 accessTime 处理 |
| 消费 Hash / UV Set TTL 到期 | 数据库正确性不受影响 |

保留简单日志与 Actuator/Micrometer 指标：生产成功/失败、消费批次大小、批次耗时、重复事件数、Redis 命中率、事务失败数、MQ 积压/消费延迟。无需自建监控平台、对账任务、消息修复控制台。日志不包含原始 IP/UA、完整 Referer、认证信息。不开展压力测试设计。

## 15. 功能验收

| 编号 | 场景 | 预期 |
|---|---|---|
| A01 | 有效 GET | 生成一个事件、消费后 PV+1 |
| A02 | HEAD/无效/过期/停用访问 | 不产生统计事件 |
| A03 | 相同 eventId 重复投递 | PV、维度和 IP 次数均不重复累加 |
| A04 | 同批包含重复消息 | 去重后统计一次，所有对应 receipt 确认 |
| A05 | 不同线程同时处理相同事件 | 唯一键只允许一份实际新增 |
| A06 | 同一访客同日多次访问 | PV 累加，UV=1 |
| A07 | 同一访客并发首次访问 | 仅一个批次增加 UV |
| A08 | 同一 IP 多次访问 | UIP=1，IP PV 按事件累加 |
| A09 | 不同访客相同 IP | UV 分别增加，UIP 不重复 |
| A10 | IP 缺失 | PV、UV 正常，UIP 不增加 |
| A11 | 同一访客跨天 | 每日 UV 分别为 1，区间 UV=1 |
| A12 | 同一访客访问同组多个链接 | 各链接 UV=1，分组区间 UV=1 |
| A13 | 迁移链接或删除分组 | 历史统计随当前归属，不重写明细 |
| A14 | 已删除链接迟到消息 | 保留发生时的访问统计 |
| A15 | 跨午夜消费 | 按原 accessTime 归属日期 |
| A16 | Redis 消费标记过期 | 数据库避免重复消费 |
| A17 | Redis UV Set 过期 | 数据库不重复增加 UV |
| A18 | 数据库事务失败 | 明细和聚合均回滚，不写成功缓存 |
| A19 | 提交后缓存失败 | 统计已完成，可 ACK |
| A20 | 提交后 ACK 失败并重投 | 不重复累加 |
| A21 | 小流量不足 500 条 | 按时间阈值及时处理 |
| A22 | 达到批次上限 | 立即触发批处理，不无限缓冲 |
| A23 | UA/地域解析失败 | 记录 Unknown，其他统计正常 |
| A24 | 新老访客范围变化 | 首次访问日按选定链接集合重新计算 |
| A25 | 查询其他用户的资源 | 404，无缓存越权 |
| A26 | 分组成员变更 | 查询使用新范围，不命中旧成员缓存 |
| A27 | 明细多页同一时间戳 | 以 id 辅助排序，无静态数据重复页 |
| A28 | 机器 UA 访问有效链接 | 与其他有效 GET 采用同一统计口径 |
| A29 | 多维度聚合 | 每个维度 PV 等于相应事件数，重复事件不计 |
| A30 | 手动刷新 | 重新读取已提交结果，不保证消费队列清空 |

## 16. 参考资料与后续事项

- RocketMQ 消费者类型、SimpleConsumer：[官方文档](https://rocketmq.apache.org/docs/featureBehavior/06consumertype/)、[Java 示例](https://github.com/apache/rocketmq-clients/blob/master/java/client/src/main/java/org/apache/rocketmq/client/java/example/SimpleConsumerExample.java)。
- Redis：[HMGET](https://redis.io/docs/latest/commands/hmget/)、[SMISMEMBER](https://redis.io/docs/latest/commands/smismember/)、[Pipeline](https://redis.io/docs/latest/develop/using-commands/pipelining/)。
- MySQL：[INSERT ... ON DUPLICATE KEY UPDATE](https://dev.mysql.com/doc/refman/8.0/en/insert-on-duplicate.html)。
- 技术参考项目：[nageoffer/shortlink](https://gitee.com/nageoffer/shortlink)，仅作为架构参考，核心代码独立实现。

最终决定：RocketMQ 承担异步事件缓冲，Java 做批次内去重与聚合，Redis Hash/Set 提供正向去重缓存，MySQL 唯一约束和单事务保证已入库事件统计的准确性。IP 去重和排行合并写入，不再单独使用 Redis UIP Set。保留查询短 TTL 缓存；不开发机器识别、独立消息表和复杂补偿系统。

尚未编码验证：SQL 迁移与 MyBatis 映射、RocketMQ SDK 接入及实际 receive 限制、批量/TTL 配置、并发事务和前端接口。Cookie 365 天、Asia/Shanghai、长期保留明细、Top N 与对比限制等沿用讨论建议，并非经测试或单独确认的配置；生产数据保留与隐私规则仍需落实。V1 不承诺零丢失或真实人数精确识别。

下一份：`07-export-design.md`，重点设计大数据量异步导出、分组成员范围固定、游标查询、流式 CSV、任务状态、下载权限及文件过期清理。
