# jobb-shortlink｜项目总体设计与开发指南

- 文档编号：01
- 版本：V1.0
- 日期：2026-12-13
- 状态：V1 业务范围与架构已确认，尚未编码、部署验证或压测。
- 产品域名：`jobb.lol`（目标部署地址，实际 DNS 与证书需配置）

## 1. 项目定位

面向个人开发者、内容创作者、运营人员及 AI Agent 的短链接管理与访问分析平台。以真实可用、轻量部署为目标，兼顾 Java 后端校招项目需要的技术深度。参考小码短链接的产品能力及 nageoffer/shortlink 的部分技术思路，独立设计与实现核心业务，不基于原项目 Fork 改造。

业务闭环：创建短链接 → 多渠道分享 → 匿名访问与跳转 → 异步统计 → Web / MCP 查询分析 → 按需导出。

三项核心业务：

1. 链接与渠道管理：固定短码、可编辑目标、分组和生命周期管理。
2. 数据统计与导出：PV/UV/UIP、多维度趋势、渠道对比、访问明细及异步 Excel 导出。
3. MCP：外部 Agent 通过 API Key 调用同一套业务服务，不开发 Agent 自身。

不追求大而全，不以使用中间件数量作为目标。当前按普通并发设计，不提前做压测、极端故障补偿或生产级高可用集群。

## 2. V1 功能边界

| 模块 | V1 功能 | 明确不做 |
|---|---|---|
| auth | GitHub OAuth、Google OIDC、自动注册、默认分组、7 天 JWT、退出 | 密码、验证码、账户合并、RBAC、Refresh Token、资料编辑 |
| group | 一级分组、重命名、删除迁移、拖拽排序、数量统计 | 多级目录、团队共享、独立权限 |
| link | 单个/批量创建、修改原网址及配置、启停、逻辑删除、分组迁移、搜索分页 | 自定义短码/域名、预约生效、二维码、独立渠道和标签表、自动抓取网页 |
| redirect | 302、Redis 映射缓存、Bloom、分布式锁、故障降级、访问事件采集 | CDN 跳转缓存、本地跳转缓存、动态路由、缓存失效任务表 |
| analytics | 精确 PV/UV/UIP、时间与地域分布、设备/浏览器/OS/网络/来源、新老访客、IP 排行、明细、渠道对比 | 机器访问识别、反作弊、Redis 计数落库、自动对账、近似去重、分库分表 |
| export | 异步 XLSX、游标分页、EasyExcel、进度与历史任务、鉴权下载 | CSV 作为 V1 导出格式、分布式调度、断点续写、自定义模板、对象存储 |
| mcp | API Key、18 个工具、只读/读写权限、远程无状态接入 | 删除链接/分组、Key 管理工具、大模型接入、对话历史、完整 MCP OAuth 授权服务器 |
| frontend | 完整业务交互、数据可视化、高品质动效 | 预设详细页面布局及视觉模板 |

其他不做：内容托管、公开广场、UTM/转化漏斗、付费订阅、微信专项能力、团队权限、自定义 SSL 证书管理。基础 HTTPS 是部署要求，与提供用户证书管理功能不同。

## 3. 全局架构

采用模块化单体 + 异步消息驱动，单一 Spring Boot 应用，模块之间通过应用服务接口协作，不独立拆分微服务。

```mermaid
flowchart TD
    V[匿名短链访客] --> N[Nginx / HTTPS]
    W[Web 控制台] --> N
    A[外部 AI Agent] --> N
    N --> R[Redirect]
    N --> H[Web API / OAuth]
    N --> M[MCP Server / API Key]
    H --> B[Auth / Group / Link / Analytics / Export]
    M --> B
    R --> C[(Redis)]
    R --> D[(MySQL)]
    R --> Q[RocketMQ]
    R --> T[302 跳转]
    Q --> S[Analytics 批量消费者]
    S --> C
    S --> D
    B --> D
    B --> C
    B --> F[异步 EasyExcel / 本地文件]
```

- Web 使用 OAuth 登录后的 JWT Cookie；MCP 使用独立 Bearer API Key；匿名短链路由不做登录鉴权。
- MySQL 是链接元数据、访问事实、统计结果及业务任务的权威存储。
- Redis 用于跳转缓存、Bloom、锁、限流、登录撤销、消息幂等/UV 去重加速和短 TTL 查询缓存；不作为统计结果唯一来源。
- RocketMQ 仅承载访问事件异步缓冲与消费；Excel 导出由独立线程池处理。
- 对外入口统一 HTTPS；Nginx 托管静态前端并反向代理 API、OAuth、MCP、匿名短链。

## 4. 技术栈与版本策略

| 层次 | 技术 |
|---|---|
| Java | JDK 21 |
| 应用 | Spring Boot 3、Spring MVC、Spring Security OAuth2 Client |
| MCP | Spring AI MCP Server WebMVC，Stateless Streamable HTTP |
| 持久层 | MyBatis、MySQL 8（满足统计 SQL 的 8.0.19+ 要求）、InnoDB、HikariCP |
| Redis | Redis 6.2+（SMISMEMBER），Spring Data Redis、Redisson |
| MQ | RocketMQ 5.x，Java gRPC SDK SimpleConsumer，Broker + Proxy Local 模式 |
| 导出 | EasyExcel，XLSX |
| 可观测性 | 基础日志、Spring Boot Actuator / Micrometer，不单独部署监控集群 |
| 前端 | 由开发模型自主选型；需支持静态构建、同源 API 和丰富交互动效 |
| 部署 | Docker Compose、Nginx、Linux 单机 2 核 2 GiB |

版本号是选型范围，不是已验证的依赖组合。Spring AI 1.1 系列为 08 文档的配置参考，开发时选择其支持的 Spring Boot 3 稳定版本，使用 BOM 管理依赖；同时验证 Java 21、RocketMQ SDK/Proxy、Redisson、EasyExcel 的兼容性。所有镜像与依赖锁定具体版本，不使用 latest。EasyExcel 上游维护状态及依赖安全需在开发阶段检查，不因此擅自改换用户已选的库。

## 5. 仓库组织

```text
jobb-shortlink/
├── backend/
│   ├── auth/          # OAuth 登录与鉴权
│   ├── group/         # 分组管理
│   ├── link/          # 短链接管理
│   ├── redirect/      # 高并发跳转
│   ├── analytics/     # 数据采集与统计
│   ├── export/        # 大数据量导出
│   ├── mcp/           # MCP 服务
│   └── common/        # 公共基础设施
├── frontend/          # 前端控制台
├── benchmark/         # 预留；本阶段不开发压测脚本
├── deploy/            # Docker Compose、Nginx、配置模板
└── docs/              # 项目设计文档
```

backend 下的模块为逻辑包，不是独立 Maven 服务。实际 Java 源码按 Maven 标准目录放入 `backend/src/main/java/...`，SQL 迁移及配置放入 resources；测试放入 `backend/src/test/java/...`。不要求为每个逻辑模块创建子工程。common 只放认证上下文、统一异常、配置、Redis/Bloom/限流等共享基础设施，不放具体业务规则。

## 6. 关键业务规则汇总

### 6.1 身份和分组

- GitHub、Google 登录均支持；首次登录在一个事务内创建用户、身份记录及默认分组。第三方邮箱相同不自动合并账户。
- JWT 7 天固定期限，不自动续期；HttpOnly Cookie；退出撤销当前 jti，其他设备和 MCP Key 不受影响。
- 每人最多 100 个分组（含默认组）；默认组可重命名、不可删除、固定置顶；普通分组可拖拽排序。
- 删除普通组时将所有链接（包括逻辑删除的链接）迁往默认组；历史统计按当前链接归属查询。
- 用户归属由认证上下文提供，拒绝客户端提供的 userId 作为授权依据。资源越权返回 404。

### 6.2 短链接管理与跳转

- 8 位区分大小写的 Base62 随机短码，SecureRandom 生成；平台全局唯一，不允许自定义、修改、重复分配。
- 全局 Bloom 预判冲突，疑似存在时查数据库；最终由 `short_link.short_code` 唯一索引保障，有限重试。按 04 文档执行提交前 Bloom 添加、提交后预热及可信状态管理。
- 一条链接代表一个渠道，名称用于渠道区分；相同目标可生成多个独立短码；批量创建最多 100 条，原子事务。
- 默认永久有效，允许过期时间修改、启停；删除不可恢复，保留短码与历史统计。过期按时间动态判断。
- 302 + `Cache-Control: no-store`。匿名有效 GET 产生访问事件；HEAD 不统计，失效链接 404，限流 429，依赖故障且不能回源 503。
- Redis 映射缓存优先，未命中时查可信 Bloom，短码级 Redisson 锁与 Double Check 回源；Redis 不可用时受控查 MySQL。
- Cache Aside：数据库提交后首次删除缓存 + 约 1 秒延时再次删除 + TTL 兜底；两次删除与重建复用同一短码锁，不引入持久化失效任务表。
- MQ 发送有界超时，异常仍跳转，允许部分统计缺失。

### 6.3 高频访问统计（核心实现）

1. 跳转端只采集事件，不做多维解析、Redis 计数或数据库统计写入。
2. Topic `shortlink-access-event`，Consumer Group `shortlink-analytics-consumer`，事件含 schemaVersion、eventId、linkId、visitorId、IP、UA、Referer、UTC accessTime；重试复用 eventId。
3. SimpleConsumer 双阈值批处理：建议 500 条或首条等待约 1 秒；每工作线程独立缓冲；具体部署并发见 10。
4. Java 批次内去重及 IP/UA 解析复用；Redis 日桶 Hash 快速检查已消费事件，Set 加速已持久化 UV 判断；批量 HMGET、SMISMEMBER 与 Pipeline。
5. 访问明细唯一 event_id、访客/IP 联合主键作为最终精确去重依据。事务内通过实际新增批次标识确定增量，仅将实际新增事件参与统计。
6. 按 link_id、日期、小时与维度进行 HashMap 预聚合；固定表及主键更新顺序，批量 INSERT/UPSERT。IP 去重与次数排行合并更新，不单独使用 Redis UIP Set。
7. 事务提交后回填 Redis 正向标记并 ACK；Redis 回填失败仍可 ACK 已持久化消息。Redis 未命中不能断定数据库不存在。
8. 查询已提交结果，今日/历史统计短 TTL 缓存；手动刷新绕过查询缓存。跨日/跨链接 UV、UIP 必须去重，不直接累加每日值。

PV 表示有效跳转请求次数，而非目标站点实际加载量。UV 表示浏览器匿名 Cookie 去重数，UIP 表示有效 IP 标识去重数。机器访问不作识别过滤。日期基于事件实际访问时间，存储 UTC，业务时区暂定 Asia/Shanghai；访客 Cookie 365 天为建议值。脱敏明细长期保留为当前设计方向，生产留存与隐私规则待落实。迟到事件按原 link_id、原日期统计，链接删除/迁移不丢弃已产生事件。

### 6.4 数据导出

EasyExcel XLSX，独立有界线程池，单用户最多 1 个待执行/运行任务。提交时固定分组链接成员、日期和筛选条件；游标分页按索引读取，分批写文件，不加载全部明细到内存，不强制提前 COUNT(*)。每 Sheet 最多 100 万数据行作为初始阈值；本地磁盘文件保留 24 小时，任务记录保留。只允许本人登录 Web 下载；不保证严格数据库快照；失败由用户重新提交。

### 6.5 MCP

远程无状态 `/mcp`，Bearer API Key；32 字节随机值 Base64URL 编码，SHA-256 哈希持久化、明文只展示一次。每用户最多 20 个有效 Key，默认永久、可设置过期时间、可撤销。READ_ONLY 与 READ_WRITE 两种权限；18 个工具（10 读、8 写）；不开放删除链接/分组、创建或撤销 Key；发起导出为写操作，查询状态为读操作，文件登录 Web 下载。服务端从可信身份上下文授权，不依赖模型指令。仅保证目标为支持手动 Bearer 配置的客户端，具体联调待验证。

## 7. 数据模型总览

| 模块 | 表 | 用途 |
|---|---|---|
| auth | sys_user、sys_user_identity | 本地用户、第三方身份 |
| group | link_group | 用户分组及排序 |
| link | short_link | 固定短码及目标元数据 |
| analytics | link_access_log | 原始访问明细及 event_id 幂等依据 |
| analytics | link_stats_hourly、link_stats_daily | 时间粒度预聚合 |
| analytics | link_dimension_stats | 统一维度 PV 聚合 |
| analytics | link_visitor_daily、link_ip_daily | 精确去重、IP 访问次数 |
| export | export_task | 异步导出业务任务 |
| mcp | api_key | 用户 API Key 哈希及权限 |

共 12 张业务表（不含迁移工具元数据表）。详细字段、索引、联合外键、SQL 以相应模块文档为准，不在本文件复制 DDL。链接及分组表不保存高频 PV/UV/UIP。所有业务 ID 对外以字符串表示，UUID 的二进制编码统一，时间以 UTC 存储，使用 InnoDB 事务。SQL 迁移按依赖执行：auth → group → link → analytics → export → mcp。

## 8. 公共工程约束

- REST 管理接口 `/api/**`、OAuth 入口 `/oauth2/**` 与 `/login/oauth2/**`、MCP `/mcp`、公开短码 `/{shortCode}` 相互隔离。Cookie 鉴权写请求保留 CSRF 防护；MCP 不接受 Web Cookie 作为凭证。
- 模块应用服务复用业务授权与事务；MCP 不通过回调本机 REST 重复实现业务。对权限、所有权、状态和参数校验在服务端执行。
- 不把远程 HTTP、Redis 网络操作或文件写入长时间混入统计数据库事务。例外如创建短码前置 Bloom 同步按 04 契约执行。
- 用户/分组锁按 03、04 文档的统一顺序获取，统计 SQL 固定主键顺序；并发正确性以数据库约束与事务为准，不滥用分布式锁。
- 禁止记录 JWT、API Key、OAuth Secret、原始 IP 或敏感请求头；来源去除 query/fragment，IP 使用稳定 HMAC 标识及掩码展示。下载路径由服务端生成。
- 不为了简历添加无真实业务用途的组件；不虚构 QPS、性能提升或已上线用户规模。

## 9. 前端设计授权

不生成详细 `09-frontend-design.md`，不锁定 UI 框架、页面布局、配色及组件库。交由负责前端的模型充分发挥视觉与交互能力，但不得删减已定义业务能力。

产品应具有成熟 SaaS 质感与独立视觉识别，动效充足、自然、流畅，让人眼前一亮；重点覆盖页面切换、数字增长、趋势与分布图表变化、列表加载、弹窗、按钮及状态反馈。动效不阻塞操作，不牺牲可读性和性能；支持响应式布局、加载/空/失败状态、键盘使用与 prefers-reduced-motion。用户应能完成登录、分组、链接管理、数据分析、导出任务与 API Key/MCP 接入全流程。静态构建产物由 Nginx 托管；不额外部署常驻 Node SSR 进程作为默认方案。

## 10. 设计文档索引与冲突处理

| 编号 | 文档 | 状态 |
|---|---|---|
| 01 | [项目总体设计](01-project-overview.md) | 本文，总体约束 |
| 02 | [登录与鉴权](02-auth-design.md) | 已设计 |
| 03 | [分组管理](03-group-design.md) | 已设计 |
| 04 | [短链接管理](04-link-design.md) | 已设计 |
| 05 | [短链接跳转](05-redirect-design.md) | 已设计 |
| 06 | [高频访问统计](06-analytics-design.md) | 已设计 |
| 07 | [大数据量导出](07-export-design.md) | 已设计 |
| 08 | [MCP 服务](08-mcp-design.md) | 已设计 |
| 09 | 前端详细设计 | 用户决定跳过，遵循本文第 9 节 |
| 10 | [项目部署](10-deployment-design.md) | 本次整理，待实际验证 |

阅读旧文档时，以后续已经确认的专项决定覆盖前序候选描述，不将候选功能重新实现。具体统一如下：

| 早期表述 | 最终执行规则 |
|---|---|
| 05 对 Redis 跳转缓存存疑、预留 Redis 计数落库 | 保留 Redis 跳转映射；统计以 06 为准，不实现 Redis 计数落库 |
| 05 访客 Cookie 建议 30 天 | 06 建议 365 天，统一配置 |
| 03/04 曾提出 MCP 删除工具 | 08 工具白名单最终决定不开放 |
| 06 末尾提及 CSV 导出 | 07 用户确定 EasyExcel XLSX |
| 前序预留 09 详细页面文档 | 不生成，前端按本文授权自主设计 |
| 05、06、07 建议的并发和连接数 | 部署环境覆盖项以 10 为准，业务规则不变 |
| 先前讨论 Redis Stream 备用方案 | 用户确认保留 RocketMQ，V1 不开发替代实现 |

旧模块文件保持原样，避免未经确认改写细节。未在文档确定的边界以最小可行实现为原则；影响业务口径、数据归属、安全或架构的变更须单独记录并确认，不擅自增加功能。

## 11. 建议开发顺序及交付门槛

| 阶段 | 实现 | 完成条件 |
|---|---|---|
| 1 | 项目骨架、依赖锁定、SQL 迁移、公共配置 | 本地依赖启动、数据库可迁移、健康检查通过 |
| 2 | Auth、Group | 双 OAuth 联调、首次登录事务、100 组限制和权限校验 |
| 3 | Link、Redirect | 短码唯一、生命周期、Bloom 初始化、跳转、双删与基础降级 |
| 4 | Analytics | 事件投递、批量消费、重复事件与访客去重、聚合、查询口径 |
| 5 | Export | 异步 XLSX、游标分页、多 Sheet、文件权限与过期清理 |
| 6 | MCP | 20 Key 限制、18 工具契约、权限隔离、目标客户端联调 |
| 7 | Frontend | 所有业务可视化，交互动效与端到端流程可用 |
| 8 | Deploy | 2 核 2G 实际启动、资源观测、基础功能验收 |

可以提前搭建前端骨架及本地开发环境；不要因等待完整视觉设计阻塞后端。各阶段优先依据对应文档的功能验收场景编写测试，普通并发测试用于检验唯一性、幂等性和事务规则，不开展压力基准测试。`benchmark/` 只预留。

## 12. 最终边界与风险

2 核 2G 保留 RocketMQ 是用户确认的首次部署方案，不意味着资源足够或已稳定上线。MQ 故障优先跳转，统计不承诺零丢失；缓存双删仅最终一致性；精确 UV 不等于真实人数；大范围 DISTINCT 查询、永久留存与 XLSX 导出仍有资源成本。所有配置值需通过实际启动与正常业务验证，不提前编造性能数据。

参考产品：https://xiaomark.com/plan/shortlink
参考开源：https://gitee.com/nageoffer/shortlink
