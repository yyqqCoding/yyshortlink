# jobb-shortlink｜分组管理模块设计

- 文档编号：03
- 版本：V1.0
- 状态：核心业务规则已确认；技术实现方案待编码验证
- 模块：`backend/group`
- 关联文档：`02-auth-design.md`；后续 `04-link-design.md`、`06-analytics-design.md`、`07-export-design.md`、`08-mcp-design.md`、`09-frontend-design.md`

## 1. 目标与功能边界

分组用于对短链接进行分类管理，并作为统计、对比和导出的查询范围。分组不是独立的权限主体，不保存访问统计结果，也不参与匿名短链接跳转的核心路径。

| 功能 | V1 范围 |
|---|---|
| 首次登录自动创建默认分组 | 支持，与用户注册处于同一事务 |
| 创建、查询、重命名、删除分组 | 支持 |
| 默认分组重命名 | 支持 |
| 默认分组删除 | 禁止 |
| 自定义排序 | 支持拖拽排序，默认分组固定置顶 |
| 单用户分组数量 | 最多 100 个，包含默认分组 |
| 单个、批量短链接迁移 | 支持，由 link 模块实现 |
| 分组链接数量 | 支持 |
| 分组统计、对比与导出 | 支持，由 analytics/export 模块实现 |
| MCP 分组管理 | 支持，与 Web 复用业务服务 |
| 多级分组、共享、独立权限、颜色和图标 | 不支持 |

V1 不引入分组独立缓存、分布式锁、软删除恢复站或历史分组快照系统。不进行压测设计。

## 2. 核心业务规则

### 2.1 归属关系

```mermaid
erDiagram
    SYS_USER ||--|{ LINK_GROUP : owns
    LINK_GROUP ||--o{ SHORT_LINK : contains
```

- 每个用户拥有一个且仅一个默认分组，可创建最多 99 个普通分组。
- 每个短链接必须属于该用户的一个分组，不能同时属于多个分组，也不能跨用户迁移。
- 分组 ID 全局唯一且不可修改；分组名称不是身份标识。
- 同一目标 URL 可对应多个短链接，允许这些链接处于不同分组。
- 重命名、排序、迁移和删除分组不改变任何短码、目标 URL、有效期或启停状态。
- 分组与渠道名称不是同一概念：分组提供管理和分析范围；渠道标识及链接备注由 link 模块定义。

### 2.2 默认分组

首次 OAuth 登录自动创建名称为「默认分组」的记录，`is_default=1`、`sort_order=0`。由 auth 模块在创建用户和第三方身份的事务内调用 `GroupService.createDefaultGroup(userId)`。初始化失败则整个注册事务回滚；重复登录不得创建新分组。

默认分组允许重命名、创建链接、移入和移出链接、统计及导出，但不得删除或取消默认属性，列表始终置顶。创建短链接时若未指定 `groupId`，Web 和 MCP 均使用当前用户的默认分组。显式传入不存在或不属于当前用户的分组时返回 404，不静默回退。

### 2.3 创建及重命名

- 名称去除首尾空白后必填，长度 1～50 个 Unicode 字符（按代码点计数），拒绝控制字符及换行；显示时作为纯文本渲染。
- 同一用户下名称不得重复，包含默认分组。不同用户可以使用同名分组。
- 建议采用 MySQL 8 的 `utf8mb4_0900_as_ci` 排序规则，英文字母大小写不敏感，重音敏感；最终以数据库唯一索引的等价规则为准。应用层校验不能替代唯一约束。
- 创建普通分组时分配当前最大普通分组排序值加 1；没有普通分组时为 1。创建前在事务中检查数量上限。
- 重命名为原名称视为成功；重复名称返回 409。仅允许修改名称，不允许客户端变更归属、默认标识或排序字段。

### 2.4 删除分组

普通分组可物理删除。删除非空分组时，所有仍关联该分组的链接记录自动迁移到当前用户的默认分组，再删除分组记录。不得删除、停用或重建这些短链接，历史访问数据保持不变。

若后续 link 模块采用软删除，则保留的链接记录也应解除对被删除分组的引用（建议一起迁移）；可见链接数与历史统计是否包含已删除链接，由 link/analytics 文档进一步定义。分组删除不会触发访问日志或统计数据的清理。

```mermaid
sequenceDiagram
    participant C as Web / MCP
    participant G as GroupService
    participant L as LinkService
    participant D as MySQL
    C->>G: 删除普通分组
    G->>D: 开启事务并锁定当前用户行
    G->>D: 校验目标分组归属、非默认属性
    G->>D: 查询默认分组
    G->>L: moveAllLinks(userId, sourceId, defaultId)
    L->>D: 批量更新链接 group_id
    G->>D: 删除原分组
    G->>D: 提交事务
    G-->>C: 返回默认分组 ID 及迁移记录数
```

任何步骤失败均回滚。若默认分组异常缺失，拒绝删除并记录系统异常，不临时创建新默认分组或删除链接。删除后的普通分组 ID 不再可用于管理、统计或创建链接。

前端删除前展示确认弹窗：「删除后，分组内的短链接将自动迁移至默认分组，短链接地址及历史访问数据不受影响。」可展示预估链接数量；实际迁移数量以事务执行结果为准。

### 2.5 排序

默认分组固定 `sort_order=0`。普通分组按 `sort_order ASC, id ASC` 展示。前端拖拽完成后提交所有普通分组的完整 ID 序列，后端重新设置连续排序值 1～N。

- 不接受默认分组 ID、重复 ID、缺失 ID 或其他用户的分组 ID。
- 事务内重新校验 ID 集合与当前普通分组集合完全一致；若同时发生创建或删除导致集合变化，返回 409 并要求刷新。
- 同一集合上的并发排序按事务提交顺序生效（最后一次成功操作覆盖此前排序）；V1 不引入版本号及复杂协同编辑。
- 删除后允许排序值存在空隙，下次拖拽时统一重排；不为每次删除重写全部分组。

## 3. 分组与统计分析

### 3.1 采用当前分组归属

用户已确认：分组统计根据查询时短链接的当前归属聚合，不维护访问发生时的历史分组归属。

例如：

| 状态 | 分组 A | 分组 B |
|---|---:|---:|
| 迁移前（链接 X 属于 A，累计 1000 PV；链接 Y 属于 B，累计 500 PV） | 1000 | 500 |
| 将 X 迁移至 B 后 | 0 | 1500 |

因此，移动链接或删除分组后，历史趋势会随当前分组成员发生变化。这是产品口径，不是统计数据丢失。

### 3.2 统计模块约束

- 原始访问明细及聚合统计均以稳定的 `link_id` 为核心归属标识；不要将可变的 `group_id` 作为唯一统计归属。
- 查询分组统计时，先验证分组属于当前用户，再按当前分组成员范围进行聚合。查询不应跨用户读取链接或统计数据。
- PV 可按链接求和；UV、UIP 不可直接将各链接或日期的独立计数相加，必须按统计范围去重（精确或近似实现及口径由 analytics 文档定义）。
- 分组迁移不重写明细、不搬迁统计表、不触发统计补偿任务。已入队尚未消费的访问事件仍按原 `link_id` 处理。
- 分组表不存储 `total_pv`、`total_uv`、`total_uip` 等冗余字段。普通分组列表只提供链接数量，不同步加载统计图表。
- 分组统计和明细导出接口由 analytics/export 模块提供；建议异步导出任务在创建时固定成员 ID 范围，后续分组迁移不改变已提交任务范围。导出快照实现、数据时间边界及已删除链接的统计口径留待相关文档确认。
- 若后续增加统计结果缓存，需处理成员变更导致的缓存失效；V1 分组管理自身不引入 Redis 缓存。

## 4. 数据库设计

### 4.1 分组表 `link_group`

| 字段 | 类型 | 约束及说明 |
|---|---|---|
| id | BIGINT | 自增主键 |
| user_id | BIGINT | 所属用户，与 `sys_user.id` 一致 |
| name | VARCHAR(50) | 用户内唯一名称 |
| is_default | TINYINT | 0 普通，1 默认 |
| sort_order | INT | 非负，默认分组为 0，普通分组大于 0 |
| created_at | DATETIME(3) | 创建时间，UTC |
| updated_at | DATETIME(3) | 更新时间，UTC |
| default_owner_id | BIGINT（生成列） | 仅默认分组等于 user_id，用于唯一约束；不对外暴露 |

建议使用 MySQL 8.0.16+、InnoDB、utf8mb4。与 auth 文档的 BIGINT 自增主键和 UTC 时间约定保持一致。

```sql
CREATE TABLE link_group (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(50) COLLATE utf8mb4_0900_as_ci NOT NULL,
    is_default TINYINT NOT NULL DEFAULT 0,
    sort_order INT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    default_owner_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN is_default = 1 THEN user_id ELSE NULL END
    ) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_group_user_name (user_id, name),
    UNIQUE KEY uk_group_default_owner (default_owner_id),
    UNIQUE KEY uk_group_user_id (user_id, id),
    KEY idx_group_user_sort (user_id, sort_order, id),
    CONSTRAINT fk_group_user FOREIGN KEY (user_id)
        REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT chk_group_default CHECK (is_default IN (0, 1)),
    CONSTRAINT chk_group_sort CHECK (
        (is_default = 1 AND sort_order = 0) OR
        (is_default = 0 AND sort_order > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- `uk_group_default_owner` 利用可空唯一列保证每个用户至多一个默认分组。至少一个默认分组由注册事务和禁止删除规则共同保证。
- `uk_group_user_name` 是同用户名称唯一的最终约束。
- `uk_group_user_id` 为后续链接表的组合外键提供被引用索引，虽然 `id` 已全局唯一，仍保留该索引以表达用户与分组的一致归属约束。
- `sort_order` 不设置唯一索引，避免批量重排过程中出现临时冲突；排序唯一及连续性由业务更新保证，删除后允许空隙。
- `link_count` 不持久化；通过链接表查询获取。分组无 `deleted` 字段，采用物理删除。

### 4.2 与短链接表的衔接

后续短链接表至少需要 `id`、`user_id`、`group_id` 字段，其中 `group_id` 非空。建议索引及约束（不是完整的链接表 DDL）：

```sql
KEY idx_link_owner_group (user_id, group_id, id),
CONSTRAINT fk_link_owner_group FOREIGN KEY (user_id, group_id)
    REFERENCES link_group (user_id, id) ON DELETE RESTRICT
```

这样即使应用发生缺陷，也不会产生指向其他用户分组的短链接。不得使用 `ON DELETE CASCADE` 删除分组内短链接。若 link 模块最终采用不同表名或软删除字段，再在其迁移脚本中落实上述约束与索引。

### 4.3 分组列表及链接数量查询

建议使用两次查询，而不是每个分组执行一次 COUNT：

```sql
SELECT id, name, is_default, sort_order, created_at, updated_at
FROM link_group
WHERE user_id = :userId
ORDER BY sort_order, id;

-- short_link 为后续模块的暂定表名
SELECT group_id, COUNT(*) AS link_count
FROM short_link
WHERE user_id = :userId
GROUP BY group_id;
```

应用层按 `group_id` 合并，无记录的分组返回 0。若链接采用软删除，数量查询应添加未删除条件；停用和过期但未删除的链接仍计入数量。查询可在同一个只读事务中获得一致的列表快照。此处不引入预聚合计数或 N+1 查询。

## 5. 事务与并发一致性

分组写入属于低频管理操作，不进入短链接跳转路径。V1 建议采用 MySQL 本地事务及每用户行锁，统一串行化同一用户的分组与链接归属变更，无需 Redis 分布式锁。

### 5.1 统一锁定协议

对创建/重命名/删除/排序分组，以及创建、迁移、删除链接等会改变链接成员集合的管理写操作，在事务内先执行：

```sql
SELECT id FROM sys_user WHERE id = :currentUserId FOR UPDATE;
```

随后读取及校验分组状态，再执行写入。必要时使用锁定读获取最新状态；必须在获得用户行锁后再建立用于数量及成员判断的读视图，避免旧快照。首次注册事务中已插入用户行，无需另开事务获取锁。

所有涉及多个分组的操作（包括批量迁移）都遵守同一顺序：先用户行，再相关资源行；禁止先持有链接/分组行锁再反向请求用户行锁。不同用户之间不共享此业务锁。后续统计消费者和匿名跳转不得获取该锁；统计以 link_id 写入独立统计表，避免将统计热点引入分组事务。

此方案有意将同一用户的成员管理写入串行化，以换取实现简单和一致性；属于本次建议的 V1 实现选择，不代表高并发性能已经验证。

### 5.2 关键事务

| 操作 | 事务内步骤 |
|---|---|
| 创建分组 | 锁用户 → 检查名称与数量 → 分配排序值 → INSERT |
| 重命名 | 锁用户 → 查询归属 → UPDATE → 唯一约束兜底 |
| 删除分组 | 锁用户 → 校验非默认 → 查询默认组 → 批量迁移 → DELETE |
| 拖拽排序 | 锁用户 → 校验完整 ID 集合 → 批量 UPDATE |
| 创建或迁移短链接 | 锁用户 → 验证目标分组及链接归属 → 写入链接 |

两次并发创建分组在达到 100 个时只能有一个成功；同名创建由唯一索引兜底。删除和创建链接同时发生时，创建先成功则该链接一起迁移；删除先成功则后续显式指定旧分组的创建失败，不产生孤立记录。

普通删除使用按 `user_id + group_id` 限定的集合更新，不逐条循环迁移。迁移和删除必须使用同一数据源、同一事务；禁止异步分段迁移后立即删除。若超大分组导致事务超时，整体回滚并提示用户稍后重试或先分批迁移链接；不在 V1 增加异步分组删除系统。

## 6. Web API 设计

所有接口均要求当前用户 JWT Cookie；状态变更请求需要 CSRF 校验。归属信息来自 `CurrentUser.userId`，请求中不接受任意 `userId`。ID 在 JSON 中使用十进制字符串。API 路径以 `/api/groups` 为前缀。

| 方法 | 路径 | 说明 | 成功状态 |
|---|---|---|---|
| GET | `/api/groups` | 获取所有分组（含链接数量） | 200 |
| POST | `/api/groups` | 创建普通分组 | 201 |
| PATCH | `/api/groups/{id}` | 重命名 | 200 |
| DELETE | `/api/groups/{id}` | 删除分组并迁移链接 | 200 |
| PUT | `/api/groups/order` | 批量更新普通分组顺序 | 204 |

以下示例使用直接 JSON 响应，与 auth 文档的资源接口一致；最终全局响应规范由项目总体设计统一，不在本模块独立引入新的包装格式。

### 6.1 查询分组

`GET /api/groups`

```json
{
  "data": [
    {"id":"10001","name":"默认分组","isDefault":true,"sortOrder":0,"linkCount":12},
    {"id":"10002","name":"项目推广","isDefault":false,"sortOrder":1,"linkCount":38},
    {"id":"10003","name":"技术博客","isDefault":false,"sortOrder":2,"linkCount":6}
  ]
}
```

最多返回 100 条，不分页。默认分组始终第一条，空分组 `linkCount=0`。该接口不返回访问统计指标。

### 6.2 创建分组

`POST /api/groups`

```json
{"name":"项目推广"}
```

响应（201，Location 指向新建资源）：

```json
{"id":"10002","name":"项目推广","isDefault":false,"sortOrder":1,"linkCount":0}
```

不允许通过创建接口指定默认分组或手动设置排序值。

### 6.3 重命名

`PATCH /api/groups/10002`

```json
{"name":"开源项目推广"}
```

响应（200）：

```json
{"id":"10002","name":"开源项目推广","isDefault":false,"sortOrder":1,"linkCount":38}
```

### 6.4 删除分组

`DELETE /api/groups/10002`

响应（200）：

```json
{"deletedGroupId":"10002","defaultGroupId":"10001","movedLinkCount":38}
```

`movedLinkCount` 指实际更新的链接记录数；未来若保留软删除记录，可能与页面可见链接数量不同。删除空分组返回 0；不存在或非当前用户的分组返回 404。重复提交已成功删除的分组返回 404，不重复迁移任何链接。

### 6.5 更新排序

`PUT /api/groups/order`

```json
{"groupIds":["10003","10002"]}
```

`groupIds` 必须包含全部普通分组，不包含默认分组，按期望的先后顺序排列。无普通分组时允许空数组。成功返回 204，无响应体。

### 6.6 错误处理

| HTTP 状态 | 建议错误码 | 场景 |
|---|---|---|
| 400 | `INVALID_GROUP_NAME` | 空名称、超长、非法字符 |
| 400 | `INVALID_GROUP_ORDER` | 排序列表重复、包含默认组、格式错误 |
| 401 | `UNAUTHENTICATED` | 未登录或凭证无效 |
| 403 | `FORBIDDEN` | CSRF 失败、账户停用 |
| 404 | `GROUP_NOT_FOUND` | 不存在或不属于当前用户的分组 |
| 409 | `GROUP_NAME_EXISTS` | 同用户分组重名 |
| 409 | `GROUP_LIMIT_EXCEEDED` | 已达到 100 个分组 |
| 409 | `DEFAULT_GROUP_IMMUTABLE` | 尝试删除默认分组 |
| 409 | `GROUP_ORDER_STALE` | 排序列表与当前分组集合不一致 |
| 503 | `SERVICE_UNAVAILABLE` | 认证依赖不可用或可重试数据库异常 |
| 500 | `GROUP_INVARIANT_VIOLATION` | 默认分组意外缺失等内部异常 |

对排序中的未知 ID 和他人 ID 统一返回不泄露归属的错误（例如 409 `GROUP_ORDER_STALE`）；不额外告知该 ID 是否真实存在。事务失败不得返回成功或部分成功。日志记录内部原因，客户端不暴露 SQL、堆栈或敏感数据。错误响应公共格式在总体设计统一。

## 7. 模块结构与内部契约

```text
group/
├── controller/
│   └── GroupController
├── service/
│   └── GroupService
├── entity/
│   └── LinkGroup
├── repository/
│   └── GroupRepository
└── dto/
    ├── GroupResponse
    ├── CreateGroupRequest
    ├── RenameGroupRequest
    ├── ReorderGroupsRequest
    └── DeleteGroupResponse
```

这是 Spring Boot 模块化单体中的逻辑包划分，不是独立微服务或独立 Maven 工程。

内部服务契约（示意，最终命名以工程统一规范为准）：

```java
public interface GroupService {
    void createDefaultGroup(long userId);
    long getDefaultGroupId(long userId);
    void requireOwnedGroup(long userId, long groupId);
    List<GroupResponse> listGroups(long userId);
    GroupResponse createGroup(long userId, String name);
    GroupResponse renameGroup(long userId, long groupId, String name);
    DeleteGroupResponse deleteGroup(long userId, long groupId);
    void reorderGroups(long userId, List<Long> groupIds);
}
```

- auth 调用默认分组初始化；该方法加入调用方注册事务，不使用 `REQUIRES_NEW`；仅供内部调用。
- link 模块调用默认分组解析与归属校验；校验和链接写入必须在同一事务及锁定协议下执行。
- group 删除时需要 link 提供按用户、源组和目标组的批量迁移能力；列表需要 link 提供分组计数查询。推荐通过小型接口/端口（如 `GroupLinkOperations`）注入实现，避免 GroupService 与 LinkService 相互依赖造成 Spring 循环依赖。实现只处理链接数据访问，不反向调用 GroupService。
- analytics/export 通过分组归属校验及 link 模块的成员查询确定范围。
- Web Controller 与 MCP Tool Handler 共用 GroupService；不得在 MCP 中复制数据库操作或绕过归属校验。

## 8. MCP 能力

| Tool | 参数（业务参数） | 作用 |
|---|---|---|
| `list_groups` | 无 | 获取当前用户的分组列表 |
| `create_group` | `name` | 创建普通分组 |
| `rename_group` | `groupId`, `name` | 修改分组名称 |
| `delete_group` | `groupId`, `confirm` | 删除普通分组并将其链接迁移到默认分组 |

API Key 认证后从统一 `CurrentUser` 获取用户身份，工具参数不接受 `userId`。所有名称、数量、默认分组及归属约束与 Web 一致。删除工具说明必须明确自动迁移行为；建议由客户端向用户展示确认，只有明确确认后才提交 `confirm=true`。该字段防止误调用，但不能替代客户端的真实用户授权。工具不得将普通重试自动解释为删除授权。

分组排序暂仅提供 Web 拖拽操作，不单独暴露 MCP 排序工具。链接迁移、分组统计及导出由对应模块的工具提供。MCP 传输、鉴权、工具 Schema 和错误映射在 `08-mcp-design.md` 统一定义。

## 9. 前端交互

分组作为短链接管理页面的侧边栏，不创建独立的分组管理页面。

- 左侧显示「我的分组」、新增按钮、分组名称及链接数量；默认分组固定在首位并显示默认标识。
- 右侧为当前分组链接列表，提供创建链接、迁移、统计与导出入口。无链接时显示空状态及创建入口。
- 首次进入默认选中默认分组；普通分组支持创建、重命名、删除与拖拽排序。默认分组仅提供重命名，不显示删除和拖拽控件。
- 新增/重命名提交前校验名称，服务端唯一约束错误显示友好提示；达到 100 个时禁用新增入口并提示数量上限。
- 删除需确认；成功后重新获取分组列表及受影响的链接列表，若删除当前选中分组则切换至默认分组。失败时保持原 UI 状态。
- 拖拽完成后提交完整排序；接口失败时恢复原顺序或重新拉取列表；并发集合冲突时提示刷新。
- 链接创建、移动、删除后刷新相关分组数量。切换分组不改变链接本身状态，不要求实时推送。
- 分组统计页应注明「按当前分组内的短链接统计，迁移链接会影响历史趋势」，避免用户误解。

最终视觉样式与路由由前端设计文档统一确定。

## 10. 功能验收（非压测）

| 编号 | 场景 | 预期结果 |
|---|---|---|
| G01 | 首次 GitHub 或 Google 登录 | 创建一个用户及一个默认分组 |
| G02 | 重复登录、并发首次登录 | 不重复创建默认分组；初始化失败时注册回滚 |
| G03 | 重命名默认分组 | 默认属性保留、始终置顶，未指定分组创建链接仍归入该组 |
| G04 | 删除默认分组 | 返回 409，无链接变更 |
| G05 | 创建普通分组 | 新组位于普通分组末尾，数量为 0 |
| G06 | 同名、空名、超长名称 | 分别拒绝；不同用户可以同名 |
| G07 | 已有 99 个普通分组加默认分组 | 第 101 个分组创建失败 |
| G08 | 已有 99 个分组，并发创建两个 | 至多一个成功，总数不超过 100 |
| G09 | 删除空普通分组 | 物理删除，迁移数量为 0 |
| G10 | 删除非空普通分组 | 所有链接迁入默认组，短码、目标、启停和过期状态不变 |
| G11 | 迁移成功后模拟删除失败 | 整体回滚，原组与链接归属保持不变 |
| G12 | 删除分组同时创建或迁入链接 | 按事务先后完成迁移或拒绝旧组，不产生孤立链接 |
| G13 | 单条及批量链接迁移 | 只能在自己的分组间迁移，短链地址不变 |
| G14 | 迁移后统计 | 原始明细不改写，分组统计按新归属聚合 |
| G15 | 分组 UV/UIP | 同一访客或 IP 跨链接重复访问不被简单累加为多个独立访客/IP（由 analytics 联调验证） |
| G16 | 拖拽排序、刷新页面 | 顺序持久化，默认组置顶 |
| G17 | 排序 ID 重复、缺失或并发成员变更 | 拒绝整个操作，不产生部分排序结果 |
| G18 | A 用户访问 B 用户分组或迁移至 B 用户组 | 拒绝且不泄露资源归属 |
| G19 | Web 与 MCP 对同一分组操作 | 共享业务约束，删除结果一致 |
| G20 | 普通分组查询含停用、过期链接 | 未删除链接纳入数量，空组为 0 |

建议覆盖 Service 单元测试、MySQL 集成测试（实际唯一约束、事务回滚及并发场景）和 Web/MCP 接口联调。不要求本阶段进行性能压测。

## 11. 已确认结论与待后续模块落实事项

已确认的五项产品决策：默认分组允许重命名；删除非空组自动迁移至默认组；历史统计按当前归属；支持拖拽排序；每用户上限 100 个分组（包含默认组）。其余范围延续本轮讨论：一级分组、默认组禁止删除、短链必须有组、分组不维护统计冗余数据。

本次补充的技术设计建议包括：MySQL 8.0.16+、名称比较规则、每用户行锁、生成列唯一约束、组合外键、完整排序序列、HTTP 错误码、删除返回实际迁移数量及 MCP 删除确认参数。这些尚未经过实现验证，若总体技术规范有变化应同步调整相关文档。

后续设计需落实：短链接表结构与删除策略、批量迁移接口、统计去重算法和已删除链接的统计口径、导出快照范围、MCP API Key 及工具协议、统一 API 响应规范。分组模块不提前决定这些模块的全部实现。

下一份文档：`04-link-design.md`，讨论短码生成、长链修改、链接状态与有效期、删除策略、批量创建与迁移、渠道/备注管理，以及与缓存和统计模块的边界。
