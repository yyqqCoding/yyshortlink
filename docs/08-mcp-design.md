# jobb-shortlink｜MCP 服务模块设计

- 文档：`docs/08-mcp-design.md`
- 版本：V1.0（业务规则已确认，待开发验证）
- 日期：2026-12-13
- 依赖：`02-auth-design.md`、`03-group-design.md`、`04-link-design.md`、`06-analytics-design.md`、`07-export-design.md`
- 本文为 V1 MCP 工具暴露范围的最终依据；若前序文档曾提出删除工具，以本文为准。

## 1. 模块定位与功能边界

MCP 是短链接平台面向外部 AI Agent 的业务入口。用户通过 Web 创建 API Key，将远程 MCP Server 配置到 Claude Code、Codex 等支持自定义 Bearer 凭证的客户端，由客户端的模型理解需求并调用工具。平台只负责执行确定性的业务操作、返回结构化数据，不接入大模型、不保存对话、不实现 Agent 工作流。

| 功能 | V1 决策 |
|---|---|
| MCP 传输 | Stateless Streamable HTTP，HTTPS `/mcp` |
| API Key 权限 | READ_ONLY / READ_WRITE |
| API Key 默认期限 | 永久，允许设置未来过期时间 |
| 每用户有效 Key 上限 | 20 个（已确认） |
| API Key 明文 | 仅创建成功时展示一次 |
| 撤销 | 支持，不恢复、不修改原 Key |
| 分组、短链接管理 | 支持查询、创建、修改、启停、迁移 |
| 数据统计 | 支持总览、趋势、分布、对比、IP 排行、综合报告 |
| 数据导出 | 提交异步任务、查询状态，登录 Web 下载 |
| 删除链接、删除分组 | 不向 MCP 开放 |
| API Key 管理 | 仅 Web 控制台 |
| MCP Resources / Prompts / Sampling | V1 不提供自定义业务能力 |
| MCP OAuth 授权服务器、动态注册、公共插件发布 | 不做 |

不额外部署 MCP 微服务，不为 MCP 新建业务数据表（API Key 表除外），不增加消息队列 Topic。无需压测，先完成业务与权限验收。

## 2. 架构与模块边界

```mermaid
flowchart TD
    A[Claude Code / Codex / MCP Client] -->|HTTPS Bearer API Key| B[MCP HTTP Endpoint]
    B --> C[API Key Authentication + Rate Limit]
    C --> D[Tool Dispatcher + Scope Guard]
    W[Web Controller] -->|JWT Cookie + CSRF| E[Application Services]
    D -->|Authenticated CurrentUser| E
    E --> F[Group / Link / Analytics / Export]
    F --> G[(MySQL)]
    F --> H[(Redis)]
    F --> I[RocketMQ / Export Executor]
```

- `mcp` 是现有 Spring Boot 模块化单体内的逻辑包，使用 Spring AI MCP Server WebMVC Starter。
- REST Controller 与 MCP Tool 是两种适配器，不互相发 HTTP 请求，直接复用业务应用服务、DTO 校验、事务和缓存处理。
- `CurrentUser(userId, authType)` 沿用 02 文档；MCP 额外携带经过认证的 keyId/scope，用于工具授权和限流，不把凭证明文传给业务服务。
- 统计查询复用 `AnalyticsQueryService`；导出复用 `ExportApplicationService`，不另建统计或导出流程。
- `/mcp` 仅用于 MCP 协议通信，不经过匿名短链跳转路由，不接受 JWT Cookie 作为认证凭证。

### 2.1 技术选型

| 技术 | 职责 |
|---|---|
| Spring AI MCP Server | 协议处理、工具注册、Schema、结果封装 |
| Spring MVC / Security | HTTP 入口、API Key 鉴权、权限控制 |
| MySQL | Key 哈希、状态、期限、用户归属 |
| Redis | 基础限流，非 Key 权威存储 |
| SecureRandom / SHA-256 | 随机凭证生成及哈希 |

版本由总体技术栈统一锁定，不单独升级 Spring Boot 以追求最新 MCP SDK。以 Spring AI 1.1 系列官方文档为配置参考，实际选用兼容稳定版本和 BOM；编译、身份上下文及客户端互通须在开发阶段验证。

配置参考（属性以锁定版本为准）：

```xml
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-mcp-server-webmvc</artifactId>
</dependency>
```

```yaml
spring:
  ai:
    mcp:
      server:
        name: jobb-shortlink
        version: 1.0.0
        protocol: STATELESS
        type: SYNC
        stateless:
          mcp-endpoint: /mcp
```

显式注册 18 个业务工具，避免将项目中其他 ToolCallback 自动暴露；根据所选版本关闭不需要的自动转换/扫描，或保证扫描范围只含 MCP 白名单。协议协商、初始化及通知响应交给 SDK；不手写 JSON-RPC 协议。Stateless 指不依赖跨请求服务器会话，不代表可以免鉴权，也不代表 HTTP 传输不能使用 SSE 响应。

## 3. API Key 业务规则

### 3.1 生命周期

- 登录用户可创建 Key，填写名称、权限、可选过期时间。名称 trim 后 1–100 字符，可重复；建议默认选择只读权限，由用户主动选择读写。
- 默认永久有效（`expire_at = NULL`）；非空到期时间必须晚于当前时间，使用带时区的 ISO 8601 字符串输入、UTC 保存。
- 有效条件：`status = 1 AND (expire_at IS NULL OR expire_at > now)`，同时要求用户状态正常。
- 每人最多 20 个有效 Key；已过期、已撤销 Key 不计入额度。过期由请求时动态判断，无需定时更新状态。
- 撤销 Key 后禁止后续通过该 Key 认证的请求；已通过认证、正在执行的请求不强制中断。撤销不可恢复；需要更换权限、名称或期限时重新创建 Key，并撤销旧 Key。
- Web 退出登录不影响已有 MCP Key；平台账户停用后所有 Key 无法访问。V1 不提供账户绑定/合并，GitHub 与 Google 的独立账户各自拥有独立 Key。
- 历史 Key 元数据保留，撤销接口可安全重复调用。列表默认返回全部状态，不提供重新查看明文或删除历史记录的接口。

### 3.2 Key 生成与存储

```java
byte[] secret = new byte[32];
secureRandom.nextBytes(secret);
String apiKey = "jobb_" + Base64.getUrlEncoder()
    .withoutPadding().encodeToString(secret);
byte[] keyHash = MessageDigest.getInstance("SHA-256")
    .digest(apiKey.getBytes(StandardCharsets.US_ASCII));
```

- 格式：`jobb_` + 43 位 Base64URL 无填充字符，共 48 字符。32 字节随机数提供 256 位随机输入；无需用户密码类慢哈希算法。
- 对完整 Key 计算 SHA-256，数据库存储 32 字节哈希，不保存明文；`key_prefix` 保存前 13 个字符（含 `jobb_`），只用于脱敏展示。
- 使用全局唯一索引保证 Key 哈希唯一；随机冲突时有限重试，其他数据库错误按正常失败处理。
- 创建事务成功后才返回完整 Key；响应 `Cache-Control: no-store`。若响应丢失，不可找回明文，用户撤销旧记录后重新创建。
- 禁止把凭证写入 URL、日志、异常信息、访问日志、统计事件、前端 localStorage 或模型工具输出。用户自行在客户端安全保存 Key。

## 4. 数据库设计

MySQL 8 / InnoDB，沿用现有 `sys_user.id` BIGINT 类型及 UTC 时间约定。

```sql
CREATE TABLE api_key (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    key_hash BINARY(32) NOT NULL,
    key_prefix VARCHAR(13) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope TINYINT NOT NULL COMMENT '0=READ_ONLY, 1=READ_WRITE',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '0=REVOKED, 1=ACTIVE',
    expire_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    revoked_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_key_hash (key_hash),
    KEY idx_user_status_expire (user_id, status, expire_at),
    KEY idx_user_created (user_id, created_at, id),
    CONSTRAINT fk_api_key_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT ck_api_key_scope CHECK (scope IN (0,1)),
    CONSTRAINT ck_api_key_status CHECK (status IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

`effectiveStatus` 由 REVOKED > EXPIRED > ACTIVE 顺序动态计算。`key_hash` 不出现在 Web/MCP DTO 中；不维护每次请求的 `last_used_at`，避免高频鉴权变成额外写入。

### 4.1 并发创建约束

不能只在事务外执行 COUNT 后 INSERT，否则同时创建可能突破 20 个有效 Key 限制。

1. 开启事务，按 `user_id` 锁定 `sys_user` 对应行（`SELECT ... FOR UPDATE`），确认账户正常。
2. 在获得用户锁后获取当前时间，以当前已提交数据统计有效 Key 数；使用 READ COMMITTED 或等价当前读保证看见之前创建事务的结果。
3. 已满 20 个则拒绝创建；否则生成并插入 Key。
4. 提交事务后返回明文。

同一用户的创建、撤销遵循用户行锁优先的顺序；不同用户互不影响。无需 Redis 分布式锁。撤销操作校验 `user_id` 和 Key ID，只修改状态及首次撤销时间，不删除历史。

## 5. 鉴权及权限设计

### 5.1 请求认证

```http
POST /mcp HTTP/1.1
Host: jobb.lol
Authorization: Bearer YOUR_API_KEY
Content-Type: application/json
Accept: application/json, text/event-stream
```

每次 HTTP 请求均进行认证，包括初始化、工具列表、工具执行及通知；不依赖客户端提供的会话 ID。

```mermaid
sequenceDiagram
    participant Client as MCP Client
    participant Filter as Security Filter
    participant DB as MySQL
    participant Tool as Tool Dispatcher
    participant Service as Application Service
    Client->>Filter: Authorization Bearer Key
    Filter->>Filter: 校验格式并 SHA-256
    Filter->>DB: 按 key_hash 查询 Key 与用户状态
    DB-->>Filter: userId / scope / status / expiry
    Filter->>Filter: 检查状态及限流
    Filter->>Tool: 传入可信身份
    Tool->>Tool: 校验工具权限和参数
    Tool->>Service: userId + 业务 DTO
    Service->>Service: 资源归属与业务规则校验
    Service-->>Client: 结构化工具结果
```

- 缺少、格式错误、未知、撤销或过期 Key：HTTP 401，统一错误提示，不泄露 Key 是否曾存在。账户停用可返回 403。
- V1 每个认证请求直接通过索引查询 MySQL，避免 API Key 鉴权缓存造成撤销延迟；MCP 不是高频公开跳转入口，不为此增加缓存一致性机制。
- 独立 SecurityFilterChain 仅处理 MCP 入口，采用无状态认证；不创建登录 Session，不从 Cookie 回退认证。仅 MCP Bearer 路由免 Web CSRF，`/api/**` 管理接口保留 JWT Cookie + CSRF 防护。
- 对 Host 与 Origin 做明确校验；非浏览器客户端无 Origin 可以接受，存在 Origin 时必须符合允许列表，否则 403。反向代理只允许可信转发头；不开放任意 CORS。
- 无状态传输不代表 Java ThreadLocal 自动跨线程可用。优先采用同步工具及 SDK 支持的每请求可信身份传递机制；必要时显式使用 transport context / 安全上下文桥接，向 service 传递不可变 principal。禁止把身份加入工具输入 Schema，禁止用请求参数恢复身份。若 SDK 的普通 ToolContext 不支持 stateless 模式，应采用该版本支持的低层注册及传输上下文接口，而非假定 `@McpTool` 能直接读取 ThreadLocal。开发时必须验证两个并发用户不会串用身份；不能完成可信传递则不启用远程工具。

### 5.2 权限矩阵

| 能力 | READ_ONLY | READ_WRITE | Web 已登录 |
|---|---|---|---|
| 查询分组、链接、统计报告 | ✓ | ✓ | ✓ |
| 查询本人已有导出任务状态 | ✓ | ✓ | ✓ |
| 创建、重命名分组 | — | ✓ | ✓ |
| 创建、更新、启停、迁移链接 | — | ✓ | ✓ |
| 发起导出任务 | — | ✓ | ✓ |
| 删除分组、删除链接 | — | — | ✓ |
| 创建、撤销 API Key | — | — | ✓ |
| 下载 Excel | — | — | ✓ |

只读权限不允许 `export_statistics`，因为它创建任务、占用线程池及磁盘。只读 Key 可以查询本人既有任务状态，但不能据此匿名下载文件。READ_WRITE 包含全部只读能力。所有工具执行均执行服务端 scope guard，不能依赖客户端工具审批或 Tool annotations 作为鉴权。工具列表 V1 可固定返回 18 个工具（描述明确权限要求），调用无权限工具返回拒绝；不要求动态生成用户工具列表。

业务资源归属校验始终通过已认证 userId 执行。即使知道其他用户的 linkId、groupId、taskId 也不能访问；返回统一 NOT_FOUND。不得接受由 Agent 传入的 userId、scope、keyId 作为授权依据。

## 6. Web API Key 管理接口

以下接口均使用 Web JWT Cookie，写请求需要 CSRF。API Key 本身不得调用这些管理接口。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/api-keys` | 创建，201，唯一一次返回明文 |
| GET | `/api/api-keys` | 分页查询本人 Key 元数据，200 |
| POST | `/api/api-keys/{id}/revoke` | 撤销本人 Key，200 |

创建请求：

```json
{"name":"Claude Code","scope":"READ_WRITE","expireAt":null}
```

创建响应（占位示例，非实际凭证）：

```json
{
  "id":"20001",
  "name":"Claude Code",
  "apiKey":"<仅本次返回的完整Key>",
  "keyPrefix":"jobb_a8K2mX9p",
  "scope":"READ_WRITE",
  "effectiveStatus":"ACTIVE",
  "expireAt":null,
  "createdAt":"2026-12-13T09:00:00Z"
}
```

列表请求 `?page=1&pageSize=20&status=ALL`；支持 ALL/ACTIVE/EXPIRED/REVOKED，最大每页 100，按 created_at DESC, id DESC 排序。返回 `items/total/page/pageSize/activeCount/activeLimit`；items 只含 id、name、keyPrefix、scope、effectiveStatus、expireAt、createdAt、revokedAt。前端显示 `keyPrefix + "••••••••"`。列表不返回 apiKey 或 keyHash。撤销已撤销 Key 返回当前状态；不存在/不属于本人返回 404；超过有效数量上限返回 409 `API_KEY_LIMIT_REACHED`。

## 7. MCP Tool 通用契约

工具名采用 snake_case；JSON 对象参数采用 camelCase，ID 一律十进制字符串，禁止额外授权字段。输入 Schema 声明 required、enum、maxItems、长度和数值边界，并在服务端再次校验。所有 PATCH 类字段需区分缺省与显式 null，不用普通 Java null 混淆两者。输出 DTO 只含必要业务字段，不包含内部实体、密钥、文件路径、SQL、原始 IP。

- 读工具：无业务状态变更，可标注 readOnlyHint=true。写工具标注 readOnlyHint=false；创建类工具不标注幂等。工具注解是客户端提示，不替代服务端权限。
- 统一返回结构化数据（SDK 支持时 `structuredContent`，兼容客户端同时提供必要 JSON 文本内容）；错误使用工具错误结果 `isError=true`。协议错误由 SDK 映射为 JSON-RPC error，不把所有工具异常转成 HTTP 500。
- 列表默认 20 条、最多 100 条；批量创建/迁移最多 100 条；渠道对比 2–20 个不同链接；分布及排行默认 Top 10、最大 50（建议初值）。不通过 MCP 返回无界访问明细或 Excel 文件内容。
- 对生成、导出等非幂等操作，客户端遇到未知执行结果不得自动重复提交，应先查询已有资源/任务并向用户确认；V1 不额外实现幂等请求表。重复 URL 合法，不能按 URL 自动合并。
- 所有时间范围沿用 06 文档：统计时区 Asia/Shanghai，日期包含首尾两天，实际 UTC 左闭右开区间。仅表示已成功入库数据。

### 7.1 公共参数定义

| 类型 | 字段及限制 |
|---|---|
| CreateLinkInput | targetUrl 必填 HTTP(S)、最长 4096；name 必填 1–100；groupId 可选，缺省默认分组；remark 可空最长 500；expireAt 可空 ISO 8601，空为永久 |
| LinkPatch | targetUrl/name/remark/expireAt/groupId 中至少一个；缺省不修改，remark:null 清备注，expireAt:null 清期限；不允许修改 shortCode、userId、status、id |
| ScopeRange | scopeType=LINK/GROUP、scopeId 必填；range=TODAY/YESTERDAY/LAST_7_DAYS/LAST_30_DAYS/ALL/CUSTOM，默认 LAST_7_DAYS；CUSTOM 必填 startDate/endDate（YYYY-MM-DD）；refresh 可选布尔，默认 false |
| CompareRange | linkIds 必填且 2–20 个不重复；range/startDate/endDate/refresh 规则同 ScopeRange，不接收 scopeId |
| Dimension | COUNTRY、PROVINCE、CITY、BROWSER、OS、DEVICE、NETWORK、CARRIER、SOURCE、HOUR_OF_DAY、DAY_OF_WEEK；与统计服务最终枚举映射，未采集维度以 UNKNOWN 处理，不虚构数据 |

## 8. 工具清单（18 个）

### 8.1 分组管理（3 个）

| Tool | 权限 | 输入 | 输出 |
|---|---|---|---|
| `list_groups` | R | 无 | groups: id/name/isDefault/sortOrder/linkCount |
| `create_group` | W | name 必填，1–50 字符 | 创建的 group |
| `rename_group` | W | groupId、name 必填 | 更新后的 group |

沿用 03 文档：分组上限 100（含默认分组）、同用户名称唯一、默认分组允许重命名但不能删除。分组排序仍由 Web 管理。不注册 `delete_group`，覆盖 03 文档曾提出的 MCP 删除能力；Web 删除与自动迁移行为不变。

### 8.2 短链接管理（7 个）

| Tool | 权限 | 输入 | 输出 |
|---|---|---|---|
| `create_short_link` | W | CreateLinkInput | link |
| `batch_create_short_links` | W | items: CreateLinkInput[]，1–100 项 | items: link[]，按请求顺序 |
| `list_short_links` | R | groupId?, keyword?（≤100）, status?=ALL/ACTIVE/DISABLED/EXPIRED/DELETED, page?, pageSize? | items/total/page/pageSize |
| `get_short_link` | R | linkId 必填 | link（允许查询本人已删除历史记录） |
| `update_short_link` | W | linkId + patch: LinkPatch | 更新后的 link |
| `set_link_status` | W | linkId、enabled 布尔必填 | linkId/status/effectiveStatus |
| `move_short_links` | W | linkIds: 1–100 个唯一 ID，groupId 必填 | movedCount/groupId |

R 表示 READ_ONLY 或 READ_WRITE；W 仅 READ_WRITE。单条 link DTO 复用 04 文档的 id、groupId、shortCode、shortUrl、targetUrl、name、remark、status、effectiveStatus、expireAt、createdAt。批量创建沿用全批事务，要么全部成功，要么全部回滚；同一目标网址可以创建多个渠道短链，名称可重复。修改目标地址、有效期、启停沿用跳转缓存失效流程；迁移不修改历史统计。启停操作不能恢复已删除记录。不注册 `delete_short_link`、批量删除等工具。

批量创建调用示例：

```json
{
  "items":[
    {"groupId":"10002","targetUrl":"https://github.com/example/project","name":"小红书"},
    {"groupId":"10002","targetUrl":"https://github.com/example/project","name":"知乎"},
    {"groupId":"10002","targetUrl":"https://github.com/example/project","name":"微信公众号"}
  ]
}
```

### 8.3 数据统计（6 个）

| Tool | 权限 | 输入 | 输出 |
|---|---|---|---|
| `get_statistics_overview` | R | ScopeRange | pv/uv/uip/timezone/startDate/endDate/generatedAt |
| `get_visit_trend` | R | ScopeRange + granularity?=AUTO/HOUR/DAY/MONTH | points: bucket/pv/uv?/uip?，日期范围及生成时间 |
| `get_visit_distribution` | R | ScopeRange + dimensionType 必填、topN? | dimensionType/items: value/pv，范围及生成时间 |
| `compare_short_links` | R | CompareRange | items: linkId/name/pv/uv/uip/trend 摘要 |
| `get_ip_ranking` | R | ScopeRange + topN? | items: maskedIp/pv/rank |
| `get_statistics_report` | R | ScopeRange + includeDimensions?（默认浏览器/设备/省份/来源，最多 4 种） | overview/trend/distributions/visitors/channels?/generatedAt |

- 总览、趋势、分布、排名、对比调用对应 `AnalyticsQueryService` 方法。综合报告聚合这些已有查询及新老访客查询，不新增统计表，不调用 LLM。分组报告可附渠道 Top 10（按 PV 排序，非全量）；无数据正常返回零与空数组。
- 小时 UV/UIP 仅在 06 文档支持的单日范围按需计算；不支持的粒度与范围组合返回参数错误或按 AUTO 选择，不能以每日 UV 求和冒充区间 UV。分组统计按当前成员（包含逻辑删除链接的历史数据），跨链接与跨日 UV/UIP 精确去重。
- 趋势输出限制为最多 366 个点（建议初值），较长 AUTO 范围可按月聚合；仍超限要求缩短范围。分布 Top N 是截断结果，应返回截断标记，不冒充全量统计。
- 复用 06 文档 Redis 短 TTL 查询缓存，授权必须先于缓存读取；`refresh=true` 可绕过缓存但仍受限流。`generatedAt` 是结果生成时间，不代表 MQ 消费水位。综合报告各子查询允许短时差异，不承诺跨查询事务快照。
- 高频 IP 仅返回脱敏展示及计数，不提供可反向推断原始 IP 的哈希值。UV 表示浏览器访客，不等于真实人数；不引入机器访问识别。

综合报告返回示例（模拟数据）：

```json
{
  "scopeType":"GROUP","scopeId":"10002",
  "timezone":"Asia/Shanghai","startDate":"2026-12-07","endDate":"2026-12-13",
  "overview":{"pv":6080,"uv":4200,"uip":3860},
  "trend":[{"bucket":"2026-12-13","pv":1200}],
  "distributions":{"DEVICE":[{"value":"Mobile","pv":3800}]},
  "visitors":{"newUv":3000,"returningUv":1200,"totalUv":4200},
  "channels":[{"linkId":"10086","name":"小红书","pv":3280,"uv":2400}],
  "generatedAt":"2026-12-13T09:00:00Z"
}
```

### 8.4 数据导出（2 个）

| Tool | 权限 | 输入 | 输出 |
|---|---|---|---|
| `export_statistics` | W | exportType、ScopeRange（refresh 不适用） | taskId/status/exportedRows |
| `get_export_status` | R | taskId 必填 | taskId/status/exportedRows/createdAt/finishedAt/expireAt/downloadUrl?/errorMessage? |

`exportType` 复用 07 文档的访问明细、聚合统计两种类型（ACCESS_LOGS / STATISTICS）。MCP 将 scopeType/scopeId 转为 linkId 或 groupId，解析固定日期边界，调用同一导出应用服务。分组成员在提交时固定，单用户最多 1 个待执行/运行任务；EasyExcel、游标分页、独立导出线程池、文件保留 24 小时均沿用 07，不在 MCP 请求中同步生成文件。

完成后返回登录态 Web 下载地址（如 `https://jobb.lol/api/exports/12001/download`），仍需要 Web JWT Cookie 并验证归属；不是公开下载链接。客户端可以提示用户打开控制台下载，不把 API Key 拼入 URL，不提供 MCP 二进制下载。失败或过期不返回可用下载地址。重复状态查询不重复创建任务。

## 9. 限流、异常与普通并发

### 9.1 基础限流

复用 `common` 的 Redis 限流组件，不引入 Sentinel 或独立网关。初始建议（配置化，未实测）：

| 对象 | 建议限制 | 目的 |
|---|---|---|
| MCP 未认证请求 | 每 IP 每分钟 60 次 | 限制无效凭证尝试 |
| MCP 已认证请求 | 每用户每分钟 120 次 | 避免多个 Key 绕过用户配额 |
| 短链创建 | 复用 link 模块创建限流，批量按条数计费 | Web/MCP 同一预算 |
| 导出 | 每用户仅 1 个待执行或运行任务 | 复用 export 模块限制 |

限流 Key 使用 `shortlink:ratelimit:mcp:ip:{ipHash}`、`shortlink:ratelimit:mcp:user:{userId}` 等命名；不得将完整 Key 放入 Redis Key。固定窗口或现有原子限流实现均可，计数及首次 TTL 设置要保证原子性。Redis 不可用时 MCP 管理能力返回受控 503，不影响匿名跳链。统计缓存不可用的降级仍遵循 06 文档。无需为正常 MCP 请求引入额外线程池；同步工具查询设置数据库及请求超时，长耗时任务使用已有导出线程池。

### 9.2 错误语义

HTTP 层认证、传输和限流异常由安全过滤链返回相应状态；合法 MCP `tools/call` 的业务失败返回工具错误结果，而不是 REST 响应外壳。SDK 负责协议级请求/方法错误。建议业务错误码（后续与总体规范对齐）：

| 错误码 | 含义 | 客户端建议 |
|---|---|---|
| INVALID_ARGUMENT | 字段、URL、日期或数量不合法 | 修改参数 |
| FORBIDDEN | Key 无对应工具权限、账户停用 | 使用有权凭证，不盲目重试 |
| NOT_FOUND | 资源不存在或不属于本人 | 检查资源 ID |
| CONFLICT | 分组同名、编辑已删除链接、导出任务进行中 | 查询当前状态 |
| LIMIT_REACHED | 分组/批次等业务数量上限 | 缩减请求 |
| RATE_LIMITED | 访问频率过高 | 降低频率，遵循 retryAfter |
| SERVICE_UNAVAILABLE | 依赖不可用或受控超时 | 查询执行状态后再决定重试 |
| INTERNAL_ERROR | 未预期业务错误 | 不暴露堆栈，返回 requestId |

示例工具错误的逻辑内容（具体封装由 SDK 实现）：

```json
{
  "isError": true,
  "content": [{"type":"text","text":"FORBIDDEN: 当前 API Key 为只读权限，无法创建短链接。"}]
}
```

工具结果中不得包含服务器绝对文件路径、SQL、完整 Key、内部异常或其他用户信息。对于写工具网络超时，客户端不能依据超时推断事务必定失败。

### 9.3 正常并发约束

- 每次调用只使用自己的不可变身份和 DTO；Tool Bean 为单例时不得在字段中保存当前用户、当前请求数据或缓存凭证。
- API Key 撤销与请求认证之间按认证时刻判断，不为已开始的业务事务额外加全局锁。
- 同一用户的短链接批量创建、分组迁移等复用前序事务与锁定规则；不在 MCP 层重复加锁。
- 消费统计与 MCP 查询保持独立。统计结果允许 MQ 消费延迟及短缓存延迟，不能用实时性为由直接读取未提交数据。
- 基础可观测性：记录 requestId、toolName、userId、keyId、耗时及结果码；不默认记录完整参数或结果，尤其不记录 Authorization。按工具汇总次数、延迟、错误数和限流数。V1 不建设独立审计平台。

## 10. 客户端接入与前端交互

控制台增加 API Keys 页面：创建弹窗（名称、权限、过期时间），成功后仅一次显示完整 Key 和复制按钮；关闭后仅可查看掩码。提供服务器地址、Claude Code / Codex 示例及撤销按钮。撤销前提示对应客户端将无法继续调用。达到 20 个有效 Key 时禁用创建入口并提示撤销或等待过期；最终以服务端校验为准。

连接地址：`https://jobb.lol/mcp`（生产域名和 HTTPS 实际可用后生效）。示例中的密钥为占位符，不是真实凭证。

### 10.1 Claude Code

```bash
claude mcp add --transport http jobb https://jobb.lol/mcp \
  --header "Authorization: Bearer YOUR_API_KEY"
```

推荐使用环境变量引用，避免把真实 Key 提交进共享项目配置。支持环境变量展开的 Claude Code 配置示例：

```json
{
  "mcpServers": {
    "jobb": {
      "type":"http",
      "url":"https://jobb.lol/mcp",
      "headers":{"Authorization":"Bearer ${JOBB_API_KEY}"}
    }
  }
}
```

用户在自己的运行环境设置 `JOBB_API_KEY`，通过 `/mcp` 或 `claude mcp list` 检查连接。若使用命令行明文参数，注意 shell 历史及本地客户端配置的凭证保护。

### 10.2 Codex

在用户级 `~/.codex/config.toml` 添加（Windows 使用用户主目录下相同相对路径）：

```toml
[mcp_servers.jobb]
url = "https://jobb.lol/mcp"
bearer_token_env_var = "JOBB_API_KEY"
```

启动 Codex 前在本地环境设置 `JOBB_API_KEY`，不要把实际值写进仓库。通过 `codex mcp list` 或客户端 MCP 管理界面确认工具可用。

### 10.3 兼容边界

采用 Streamable HTTP + 自定义静态 Bearer 凭证，是本项目的私有接入方案，不宣称完整实现 MCP HTTP OAuth 授权规范。只面向能够手动配置认证 Header 或 Bearer 环境变量的客户端；不保证所有托管客户端、公开插件目录或自动 OAuth 连接流程可使用。客户端版本及真实互通需开发后验证。不提供旧版独立 HTTP+SSE 端点、stdio 代理或 OAuth 授权服务器。

## 11. 模块代码组织

```text
mcp/
├── config/
│   ├── McpServerConfig.java
│   └── McpSecurityConfig.java
├── security/
│   ├── ApiKeyAuthenticationFilter.java
│   ├── ApiKeyPrincipal.java
│   └── McpScopeGuard.java
├── controller/
│   └── ApiKeyController.java
├── service/
│   └── ApiKeyService.java
├── tools/
│   ├── GroupMcpTools.java
│   ├── LinkMcpTools.java
│   ├── AnalyticsMcpTools.java
│   └── ExportMcpTools.java
├── entity/
│   └── ApiKey.java
├── repository/
│   └── ApiKeyRepository.java
└── dto/
```

业务适配器伪代码（不假设某个 Spring AI 注解签名或 ThreadLocal 可跨线程使用）：

```java
// principal 由经过验证的 SDK 请求上下文/安全桥接传入，绝不来自工具 JSON。
ShortLinkResult createShortLink(ApiKeyPrincipal principal, CreateLinkInput input) {
    scopeGuard.requireWrite(principal);
    return linkService.create(principal.userId(), input.toRequest());
}
```

注册工具时用显式 Schema 仅暴露 `CreateLinkInput` 的业务参数。工具处理器从认证上下文获取 principal 后调用此适配器；若无法获取则拒绝，而不是使用默认用户。`common` 复用统一异常、限流和参数规则；`auth` 提供 CurrentUser；其他模块不依赖 MCP 层。

## 12. 功能验收（不含压测）

| 编号 | 场景 | 预期 |
|---|---|---|
| M01 | 登录后创建只读 Key | 返回一次明文，DB 只存哈希及前缀 |
| M02 | 创建读写 Key，不指定期限 | 永久有效 |
| M03 | 过去的过期时间 | 拒绝创建 |
| M04 | 查询 Key 列表 | 不返回明文、哈希 |
| M05 | 已有 19 个有效 Key，并发创建两个 | 仅一个成功，有效数量不超过 20 |
| M06 | 存在过期或撤销 Key | 不占有效额度 |
| M07 | 撤销 Key 后再次使用 | 后续认证失败 |
| M08 | 重复撤销本人 Key | 幂等，保留首次撤销时间 |
| M09 | 撤销他人 Key | 返回 404，不改变数据 |
| M10 | 无 Key、伪造 Key、过期 Key | HTTP 401 |
| M11 | Web Cookie 单独调用 MCP | 拒绝 |
| M12 | API Key 单独调用 Web Key 管理接口 | 拒绝 |
| M13 | Web 退出登录 | MCP Key 不受影响 |
| M14 | 账户停用 | 对应 Key 全部不可用 |
| M15 | 非允许 Origin | HTTP 403 |
| M16 | 只读 Key 调用查询工具 | 正常返回本人数据 |
| M17 | 只读 Key 调用创建、修改、启停或导出 | 拒绝，无业务副作用 |
| M18 | 读写 Key 调用工具列表 | 仅预定 18 个工具 |
| M19 | 手动构造删除链接/分组工具调用 | 未注册，不能执行 |
| M20 | 查询、修改、导出他人资源 | NOT_FOUND，无泄漏 |
| M21 | 两个用户同时执行工具 | 身份及数据隔离，无串用 |
| M22 | 创建同目标的三个渠道链接 | 三个独立短码，保留各自统计 |
| M23 | 批量创建含非法条目 | 整个批次回滚 |
| M24 | 修改目标网址、启停链接 | 复用 05 文档缓存失效逻辑 |
| M25 | 迁移分组后查询报告 | 使用当前分组归属及正确 UV/UIP 口径 |
| M26 | 空分组统计、超大分页或对比集合 | 零/空结果或明确参数错误 |
| M27 | 重复查询统计与手动刷新 | 遵循 06 文档缓存与 generatedAt 规则 |
| M28 | 读写 Key 提交导出 | 返回 taskId，不等待 Excel 生成 |
| M29 | 查询已完成导出并匿名访问下载地址 | 状态可查，匿名下载拒绝 |
| M30 | 已登录本人下载有效文件 | 正常下载；他人或过期任务拒绝 |
| M31 | 多 Key 并发请求超用户配额 | 触发统一限流 |
| M32 | Claude Code / Codex 配置连接 | 初始化、列工具、读写调用及错误映射符合预期 |
| M33 | Redis 限流或 MySQL 鉴权不可用 | 受控错误，不绕过鉴权，不影响匿名跳转职责 |
| M34 | 日志、工具结果及错误响应检查 | 不出现真实 API Key、未脱敏 IP 或其他用户数据 |

## 13. 最终结论与后续事项

V1 确定：Spring AI 无状态远程 MCP、20 个有效 Key 上限、只读/读写两类权限、默认永久且支持自定义期限、18 个业务工具、不开放删除链接及分组、Web 登录后下载文件。API Key 直接查 MySQL，Redis 仅用于相关限流及复用已有统计缓存；不新增专用 MQ 业务链路。

本文补充的建议实现包括：默认选只读、导出提交归入写权限、撤销保留历史记录、API Key 分页、用户行锁控制配额、固定工具列表、查询与限流初始参数。这些是为补齐实现契约作出的技术/产品默认决定，尚未经过实际编码及客户端联调，不代表性能实测值。Spring Boot / Spring AI 具体版本、安全上下文传递方式、代理配置及客户端兼容性在开发和部署阶段验证。

前序文档衔接：03/04 文档曾提出 MCP 删除能力，本次明确覆盖，仅 Web 保留删除；07 文档下载鉴权确定为 Web JWT Cookie；06 文档的机器访问不做、精确 UV/UIP 及统计缓存规则不变。无需修改原数据库业务设计。下一步讨论 `09-frontend-design.md`，重点确定页面结构、链接分组交互、统计图表、导出任务与 API Key 管理界面。

## 14. 参考资料

以下官方资料用于技术选型与配置核对（2026-12-13 查阅），实际依赖版本需统一锁定：

- Spring AI MCP Server Starter（1.1）：https://docs.spring.io/spring-ai/reference/1.1/api/mcp/mcp-server-boot-starter-docs.html
- Spring AI Stateless MCP Server（1.1）：https://docs.spring.io/spring-ai/reference/1.1/api/mcp/mcp-stateless-server-boot-starter-docs.html
- MCP Streamable HTTP 传输规范（2025-11-25）：https://modelcontextprotocol.io/specification/2025-11-25/basic/transports
- Claude Code MCP 配置：https://code.claude.com/docs/en/mcp
- Codex 配置参考：https://developers.openai.com/ja-JP/docs/config-file/config-reference
