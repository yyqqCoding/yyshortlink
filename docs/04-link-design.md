# jobb-shortlink｜短链接管理模块设计

- 文档编号：04
- 版本：V1.0
- 状态：短码及布隆过滤器方案已确认；其余按上一轮推荐方案定稿，技术细节待编码验证
- 模块：`backend/link`
- 关联：`02-auth-design.md`、`03-group-design.md`、`05-redirect-design.md`、`06-analytics-design.md`、`08-mcp-design.md`

## 1. 目标及范围

管理从长网址到固定短码的映射及完整生命周期。Web 与 MCP 调用相同的应用服务。匿名跳转由 redirect 模块负责；访问统计和导出分别由 analytics、export 模块负责。

| 功能 | V1 |
|---|---|
| 单个、批量创建短链接 | 支持，单批最多 100 条 |
| 修改目标地址、名称、备注、有效期 | 支持 |
| 启用、停用、逻辑删除 | 支持；删除不可恢复 |
| 分组迁移、批量操作 | 支持，只能在本人分组间迁移 |
| 搜索、筛选、分页 | 支持 |
| 同一目标多渠道链接 | 支持，以链接名称区分渠道 |
| 自定义短码、短链修改、预约生效 | 不支持 |
| 二维码、自定义域名、独立渠道/标签表、动态路由 | 不支持 |
| 自动抓取网页信息、团队权限 | 不支持 |

不进行压测设计。域名以 `jobb.lol` 为产品示例，通过部署配置提供固定的公开短链基址，禁止从任意请求 Host 拼接地址。

## 2. 业务规则

### 2.1 归属与渠道

- 每个短链接属于一个用户和该用户下的一个分组。未指定分组使用默认分组。
- 同一 URL 可重复创建不同短码，不以 URL 去重；名称可重复，不维护独立渠道表。
- 修改分组不改变跳转映射。历史统计始终使用 `link_id`，分组统计按链接当前归属计算。
- 删除分组时，包括已删除链接在内的全部链接记录一起迁移至默认分组，与 03 文档一致。
- 分组可见链接数排除已删除链接；分组历史统计包含它们。跨链接 UV/UIP 不直接求和。

### 2.2 字段与校验

| 字段 | 规则 |
|---|---|
| targetUrl | 必填，最多 4096 字符；合法绝对 HTTP/HTTPS URL |
| name | 建议必填，trim 后 1～100 字符，可重复 |
| remark | 可空，最多 500 字符 |
| groupId | 可省略；指定时必须属于本人 |
| expireAt | 可空，空表示永久；新设置的时间必须晚于当前时间 |
| shortCode | 系统生成，8 位 ASCII Base62，大小写敏感，不接受客户端指定 |

目标 URL 保留查询参数与 fragment，不擅自排序、删除或重写。拒绝非法主机、控制字符、用户信息段、非 HTTP(S) 协议以及指向平台短链服务自身的目标（按规范化后的配置主机识别）；不主动访问用户网址。对恶意链接建立基础限流和运营停用能力；协议校验不能识别所有钓鱼网站或间接循环。

所有时间持久化为 UTC，接口采用 ISO 8601 带时区的时间字符串；用户界面按本地时区展示。JSON 中 BIGINT ID 统一使用十进制字符串。

### 2.3 生命周期

持久化状态：0 DISABLED、1 ACTIVE、2 DELETED；EXPIRED 是动态计算的展示状态，不写入数据库。有效状态判断优先级：DELETED > DISABLED > EXPIRED > ACTIVE。

| 操作 | 约束与结果 |
|---|---|
| 创建 | 默认 ACTIVE，默认永久有效 |
| 停用 | 非删除记录可停用，立即触发跳转缓存失效流程 |
| 启用 | 非删除记录可启用；若时间已到期仍不能跳转 |
| 修改有效期 | 可设置未来时间或 null；已过期 ACTIVE 链接可恢复有效；DISABLED 不自动启用 |
| 修改目标网址 | 保持短码及 link_id 不变，统计继续累加 |
| 删除 | 逻辑删除并记录 deleted_at，不可恢复、不重用短码；保留统计 |

跳转有效条件：`status = 1 AND (expire_at IS NULL OR expire_at > now)`。不通过定时任务批量更新过期状态。已删除链接不允许任何普通编辑；分组删除事务仍可迁移其归属，以满足外键并保留统计。默认列表排除已删除，可显式筛选查看其历史统计。

## 3. 短码生成与全平台唯一性

### 3.1 算法

`SecureRandom` 从 `0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz` 中独立均匀选取 8 次（`nextInt(62)`），组成固定长度短码。理论空间 `62^8 = 218340105584896`。无需雪花算法、URL 哈希、独立发号器或短码生成分布式锁。

短码全局唯一，与用户、分组及 URL 无关。使用 MySQL `UNIQUE(short_code)` 及 ASCII 二进制排序规则作为最终约束。删除后保留原记录和唯一键，不再分配历史短码。

### 3.2 全局布隆过滤器（已确认）

同一过滤器同时用于创建时预判冲突与跳转缓存未命中时防穿透。

| 检查结果 | 创建 | 跳转缓存未命中 |
|---|---|---|
| false | 跳过 SELECT 查重，尝试 INSERT | 过滤器可信时可拒绝不存在的短码 |
| true | 查 MySQL（包含删除记录）；确实存在则重试，否则尝试 INSERT | 继续查询数据库或回源保护流程 |
| 不可用/不可信 | 不相信否定判断；见降级策略 | 跳过过滤器，受控回源 |

数学上的无假阴性仅适用于完整、正确维护的过滤器；不代表 Redis 故障或并发过程中不会遗漏。布隆过滤器不负责原子占位，不保证唯一性。随机冲突本身很低，生成阶段使用过滤器主要是复用跳转的基础设施，不承诺降低整体创建延迟。

### 3.3 创建流程

```mermaid
flowchart TD
    A[校验参数及分组] --> B[生成八位随机短码]
    B --> C{布隆过滤器可能存在?}
    C -->|否| E[尝试 INSERT]
    C -->|是| D{MySQL 中确实存在?}
    D -->|是| B
    D -->|否| E
    E --> F{短码唯一键冲突?}
    F -->|是| B
    F -->|否且插入成功| G[事务提交前加入布隆过滤器]
    G --> H{添加操作成功?}
    H -->|否| I[回滚事务]
    H -->|是| J[提交 MySQL 事务]
    J --> K[提交后初始化或失效缓存]
    K --> L[返回短链接]
```

- 每条记录最多 5 次候选生成尝试（含首次）。重复键重试只针对 `uk_short_code`，其他约束错误直接处理。耗尽返回 `SHORT_CODE_GENERATION_FAILED`（503）。
- SQL 必须实际执行并检查结果后再添加过滤器，不能将延迟 flush 的 ORM 操作当作插入成功。对同一事务中可恢复的唯一键冲突使用明确的 JDBC/MyBatis 执行边界或保存点；若框架将事务标记为 rollback-only，则回滚并按事务边界重试，不继续提交坏事务。
- 并发两个线程获得相同短码时，即使二者都收到 false，唯一索引也只允许一条记录提交。失败方重新生成。
- MySQL INSERT 成功但尚未提交时，将短码加入 Redis 布隆过滤器；添加命令失败或结果不确定时回滚。添加 API 返回“已存在/未改变位”不等于失败。
- 事务回滚后，过滤器可能留下额外标记，这是允许的假阳性。禁止清除普通布隆位；历史已分配码仍受唯一索引约束。
- 批量创建在一次事务中完成全部记录插入及过滤器添加，全部成功后才返回。失败可留下过滤器额外标记，但不会产生部分提交链接。
- Redis 与 MySQL 并无分布式原子事务；Redis 数据丢失、恢复与故障切换必须显式处理。

### 3.4 实现与初始化

建议使用 Redisson `RBloomFilter<String>`，与应用全局唯一短码空间对应：

```java
RBloomFilter<String> bloom = redissonClient.getBloomFilter("shortlink:bloom:codes:v1");
bloom.tryInit(10_000_000L, 0.001);
```

| 配置 | 建议值 |
|---|---|
| 预计容量 | 1000 万历史短码 |
| 目标误判率 | 0.1% |
| 理论位数组 | 约 17.14 MiB（不含元数据） |
| Key | `shortlink:bloom:codes:v1`，包含版本 |
| TTL | 无 |
| 数据源 | MySQL short_link 全量记录，包括停用、过期、删除 |

`tryInit` 只初始化结构，不代表已有数据库短码全部加载。不得把空过滤器标为 READY。布隆数据及配置不能被普通缓存淘汰；持久化和故障恢复策略由部署文档明确。监控容量、异常与误判率，接近容量时以新版本重建。

### 3.5 一致性及恢复

- 维护 `UNREADY / BUILDING / READY` 状态；只有确认过滤器完整并与当前 Redis 实例/版本对应时，才允许以 false 直接拒绝跳转。
- 初次部署、检测到数据丢失、恢复/切换、配置异常时进入非 READY；不能仅以 Key 存在判断可信。无法检测到的静默丢失仍是风险，需依赖部署约束及后续校验机制，不能宣称绝对无漏判。
- V1 重建采取维护模式：先暂停所有实例的新建链接并等待在途创建事务结束；现存链接跳转继续走缓存或受控 MySQL 回源；按主键游标分页扫描完整短码表，构建新版本过滤器，完成后切换并标记 READY，再恢复创建。失败维持不可信状态。单体多实例时需要共享维护状态及创建屏障，不能只靠进程内标记。
- Redis/过滤器不可用时，V1 创建接口返回 503 或回滚在途事务；已有链接尽量继续访问。更新目标、迁移、停用、过期、删除均不移除过滤器元素。
- 在提交前添加过滤器会使并发回源读到未提交的新链接。V1 跳转对布隆命中但数据库不存在的结果不写长期空缓存（建议初版不缓存该类空结果），避免新链接被旧空缓存覆盖；进一步保护规则见 05 文档。

## 4. 数据库设计

与前两份文档一致，使用 MySQL 8.0.16+、InnoDB、BIGINT 自增主键，连接时区 UTC。

```sql
CREATE TABLE short_link (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    short_code VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_url VARCHAR(4096) NOT NULL,
    name VARCHAR(100) NOT NULL,
    remark VARCHAR(500) NULL,
    status TINYINT NOT NULL DEFAULT 1,
    expire_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    deleted_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_short_code (short_code),
    KEY idx_link_owner_group (user_id, group_id, id),
    KEY idx_link_user_group_status (user_id, group_id, status, id),
    KEY idx_link_user_created (user_id, created_at, id),
    CONSTRAINT fk_link_owner_group FOREIGN KEY (user_id, group_id)
        REFERENCES link_group (user_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_link_code CHECK (CHAR_LENGTH(short_code) = 8),
    CONSTRAINT chk_link_status CHECK (status IN (0, 1, 2)),
    CONSTRAINT chk_link_deleted CHECK (
        (status = 2 AND deleted_at IS NOT NULL) OR
        (status IN (0, 1) AND deleted_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

应用层进一步校验 Base62 字符范围。统计字段不进入 short_link，避免访问消费者争抢链接元数据热点行锁。统计表和日志表由 06 文档设计，以 `link_id` 关联；缓存值不依赖 group_id（迁移不影响跳转）。后续如需缓存版本字段或失效任务表，由 05 文档补充迁移，不在此预设实现。

## 5. 事务与并发

沿用 03 文档：管理事务先 `SELECT id FROM sys_user WHERE id = :userId FOR UPDATE`，再读取分组/链接，验证归属并写入。涉及多个链接按 ID 顺序锁定，保持统一锁顺序。首次创建、迁移及删除与分组删除串行化；匿名跳转及统计消费者不获取用户行锁。

| 操作 | 事务语义 |
|---|---|
| 单个创建 | 校验分组 → 插入 → 添加 Bloom → 提交 |
| 批量创建 | 最多 100 项；全部成功或全部回滚 |
| 编辑、启停、删除 | 验证所有权与状态 → 更新 → 提交后处理缓存 |
| 批量迁移 | 同一目标分组，校验全部链接及归属；全成功或全回滚 |
| 批量启停/删除 | 最多 100 个不同 ID；全部合法后统一更新 |

同一用户写操作串行化为 V1 的简化选择。短码唯一索引仍能约束跨用户并发。缓存初始化或更新在提交后执行，失败不能假装数据库已回滚；缓存失效补偿、旧值回填及一致性窗口在 05 文档确定。名称、备注、分组变更不需要刷新只包含跳转字段的缓存。

## 6. API 契约

Web 接口使用 JWT Cookie，写请求执行 CSRF 校验。MCP 使用独立 API Key 认证，复用服务，不信任客户端提供的 userId。

| 方法 | 路径 | 功能 | 成功状态 |
|---|---|---|---|
| POST | `/api/links` | 创建 | 201 |
| POST | `/api/links/batch` | 批量创建 | 201 |
| GET | `/api/links` | 分页列表 | 200 |
| GET | `/api/links/{id}` | 详情（含已删除历史记录） | 200 |
| PATCH | `/api/links/{id}` | 编辑字段，含单条分组迁移 | 200 |
| PATCH | `/api/links/{id}/status` | 启停 | 200 |
| DELETE | `/api/links/{id}` | 逻辑删除 | 204 |
| POST | `/api/links/batch/move` | 批量迁移 | 200 |
| POST | `/api/links/batch/status` | 批量启停 | 200 |
| POST | `/api/links/batch/delete` | 批量删除 | 200 |

### 6.1 创建

```json
{"groupId":"10001","targetUrl":"https://github.com/example/project","name":"GitHub 推广","remark":"个人项目宣传","expireAt":null}
```

响应示例：

```json
{"id":"10086","groupId":"10001","shortCode":"a8K2mX9p","shortUrl":"https://jobb.lol/a8K2mX9p","targetUrl":"https://github.com/example/project","name":"GitHub 推广","remark":"个人项目宣传","status":"ACTIVE","effectiveStatus":"ACTIVE","expireAt":null,"createdAt":"2026-12-13T09:00:00Z"}
```

批量创建请求 `{"items":[...]}`，每项使用单条创建结构，返回 `{"items":[...]}`，顺序与请求一致。前端同 URL 多渠道表单转换为多项请求即可。重复目标或名称合法。创建不是天然幂等操作；前端防重复提交，MCP 不自动重试结果未知的创建调用；若以后需要网络重试幂等键，另行定义持久化契约。

### 6.2 编辑及批量操作

PATCH 支持 `targetUrl/name/remark/expireAt/groupId`，缺省不修改；`expireAt:null` 清除期限，`remark:null` 清除备注，其余必填字段不接受 null。空 PATCH 拒绝，禁止写入 ID、短码、所有权、统计指标、删除状态。

启停请求 `{"enabled":false}`；批量迁移 `{"ids":["10086","10087"],"groupId":"10002"}`；批量启停 `{"ids":["10086"],"enabled":true}`；批量删除 `{"ids":["10086"]}`。批量成功可返回实际变更数量。重复停用/启用相同状态及重复删除本人已删除链接为幂等操作；普通编辑已删除链接返回 409，重复删除不改变原删除时间。

### 6.3 列表

`GET /api/links?groupId=10001&keyword=github&status=ALL&page=1&pageSize=20`

- groupId 可选，缺省查询本人所有组；指定分组先验证归属。
- keyword 匹配名称、备注、短码、原网址，参数化 SQL 并转义 LIKE 通配符；限制关键词长度（建议 100）。短码搜索保持大小写敏感。
- status 取 ALL（排除删除）、ACTIVE、DISABLED、EXPIRED、DELETED；用统一 effectiveStatus 规则筛选。
- page 从 1 开始，pageSize 默认 20、最大 100；默认 `created_at DESC, id DESC`，可选正序。管理列表采用普通分页，不把访问明细的深分页问题引入此模块。
- 返回 `items/total/page/pageSize`，列表内 PV/UV/UIP 由 analytics 一次批量查询补充，而非逐条查询；统计不可用时不要伪造 0，可标记不可用。

### 6.4 异常

| HTTP | 场景 |
|---|---|
| 400 | 非法 URL、参数、过期时间、批量超限 |
| 401 | 未认证 |
| 403 | CSRF 等安全校验失败 |
| 404 | 不存在或不属于本人资源 |
| 409 | 编辑已删除记录等状态冲突 |
| 429 | 创建频率过高 |
| 503 | 短码尝试耗尽、创建所需 Bloom/Redis 不可用等 |

统一错误码及响应信封待总体接口规范确定。限制请求体大小，采用基础用户级创建限流（批量按条数计费，具体阈值配置化）。暂不设置用户链接总数硬上限。

## 7. 模块结构与协作

```text
link/
├── controller/          # LinkController
├── service/             # LinkApplicationService
├── domain/              # LinkStatus, LinkPolicy
├── generator/           # ShortCodeGenerator
├── repository/          # ShortLinkRepository
├── entity/              # ShortLink
└── dto/
```

全局 Bloom 适配器由 common 基础设施实现，供 link 与 redirect 共用。group 服务负责默认分组解析与归属校验；事务边界遵守 03。redirect 提供提交后缓存失效/初始化协议；analytics 负责统计查询；MCP 只作为适配层。

MCP 候选工具：`create_short_link`、`batch_create_short_links`、`list_short_links`、`get_short_link`、`update_short_link`、`set_link_status`、`move_short_links`、`delete_short_link`。具体工具协议及破坏性操作确认机制由 08 文档决定。

## 8. 前端交互

分组左侧导航；右侧链接列表显示名称、短网址、原网址、有效状态、创建时间、统计摘要。支持复制、筛选、搜索、分页、批量操作。创建表单默认当前分组/默认分组、永久有效；批量表单可由同一目标多个渠道名称生成请求项。编辑时短码只读。删除明确提示不可恢复、地址失效、历史统计保留。已删除记录从专门筛选入口查看，不提供编辑按钮。详细视觉样式由 09 文档决定。

## 9. 功能验收（不含压测）

1. 同一目标重复创建得到不同短码，大小写敏感，长度固定。
2. 模拟随机生成重复短码，数据库唯一键兜底并有限重试。
3. 两个用户并发生成相同短码，最多一个成功占用。
4. Bloom false 跳过预查，但不跳过 INSERT 唯一约束。
5. Bloom true 且数据库无记录时，仍允许尝试插入。
6. Bloom 写入失败时创建事务回滚；事务回滚残留标记不阻止合法创建。
7. 空、重建中或不可信过滤器不会被用于否定合法链接。
8. 删除短码永久不可复用；重建包括删除记录。
9. 创建缺省分组时自动归入默认组；越权分组拒绝。
10. 批量一项失败，数据库无部分提交。
11. 分组删除与链接创建并发不产生孤立记录。
12. 修改目标保持短码及历史统计不变。
13. 停用、过期、删除不能跳转；延长 ACTIVE 过期链接可恢复。
14. DISABLED 链接延长有效期仍停用。
15. 删除记录不可恢复，分组统计保留其历史数据。
16. 删除分组时其已删除链接记录也迁移。
17. 跨用户读取/修改/批量操作拒绝且无部分变更。
18. 管理列表状态筛选与跳转判定一致，分页排序稳定。
19. 非法协议、平台自身目标、控制字符等被拒绝。
20. Web 与 MCP 同样受业务规则、所有权和限流约束。

## 10. 已定方案及后续事项

已确认采用 SecureRandom + 8 位 Base62 + 全局 Bloom 预判 + MySQL 全局唯一索引 + 有限重试，且跳转复用同一过滤器。其余管理业务沿用上一轮推荐方案，包括默认永久、无预约生效、逻辑删除不可恢复、批量上限 100、名称代替渠道表、暂不引入标签。新增的名称必填、状态优先级、重复操作语义、缓存故障降级及 API 参数限制属于实现建议，未经过编码验证。后续 05 明确缓存结构、回源保护、失效可靠性、302 响应及事件投递边界；06 明确统计口径和数据持久化；暂不压测。
