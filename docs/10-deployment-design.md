# jobb-shortlink｜项目部署设计

> 状态说明：本文是早期部署规划，不是当前实施手册。其 Java 21、OAuth、GeoIP、Nginx 及容器拓扑与已确认方案冲突。当前以 [当前已确认方案](00-current-decisions.md)、仓库中的 `jobb-shortlink.service`、`runtime-compose.yml`、`runtime-Caddyfile` 和 `deploy/` 为准。服务器状态尚未在本轮重新核验。

- 文档编号：10
- 版本：V1.0
- 日期：2026-12-13
- 状态：用户确认首次部署使用 2 核 2G 单服务器并保留 RocketMQ；资源配置为尝试值，尚未部署验证。
- 关联：[总体设计](01-project-overview.md)、[跳转](05-redirect-design.md)、[统计](06-analytics-design.md)、[导出](07-export-design.md)、[MCP](08-mcp-design.md)

## 1. 部署目标与范围

在已有 2 核 2 GiB 云服务器上启动完整 V1，满足低负载个人使用、正常业务联调和校招演示。使用 Docker Compose 管理单机服务，暂不升级服务器、不更换 RocketMQ、不开发双 MQ 适配、不做集群及压测。实际资源不足时再调整配置或升级规格。

2 GiB 不等同于各 JVM 最大堆之和可用。操作系统、JVM 非堆/直接内存、线程栈、MySQL、Redis、RocketMQ mmap 与文件缓存、Excel 临时文件均消耗资源。不能承诺全部服务在该规格下稳定运行，启动、正常访问、统计消费和导出必须实际验证。

## 2. 部署拓扑

```mermaid
flowchart TD
    U[浏览器 / Agent / 短链访客] -->|HTTPS 443| N[Nginx]
    subgraph Host[Linux 2 核 2 GiB / Docker Compose]
      N -->|静态文件| F[Frontend dist]
      N -->|HTTP 内网| B[Spring Boot 单实例]
      B --> M[(MySQL)]
      B --> R[(Redis)]
      B -->|gRPC| Q[RocketMQ Broker + Local Proxy]
      Q --> NS[NameServer]
      B --> E[本地导出卷]
    end
```

| 服务 | 数量 | 职责 |
|---|---:|---|
| nginx | 1 | HTTPS、静态前端、路由代理 |
| backend | 1 | 所有 Spring Boot 模块、MCP、消费与导出线程 |
| mysql | 1 | 业务与统计持久化 |
| redis | 1 | 缓存、Bloom、幂等辅助、限流、JWT 撤销 |
| nameserver | 1 | RocketMQ 路由发现 |
| broker | 1 | RocketMQ Broker + Local Proxy（同进程模式） |

不部署 Dashboard、Nacos、Gateway、Elasticsearch、MinIO、Prometheus、Grafana 或常驻前端 SSR 进程。前端与后端镜像优先在本地开发机或 CI 构建，避免在 2G 服务器上执行 Maven/Node 大型编译。

## 3. 技术版本与镜像锁定

- Java 21，Spring Boot 3 及兼容 Spring AI MCP 版本；应用以可执行 JAR 打包，使用匹配的 JRE 镜像。
- MySQL 8，最低满足 06 文档的 8.0.19+ SQL 语法要求；Redis 6.2+，使用支持 SMISMEMBER 的客户端或 Pipeline 替代调用。
- RocketMQ 5.x，NameServer、Broker 和 Local Proxy 使用一致兼容版本；客户端使用 5.x gRPC SDK 的 SimpleConsumer。
- Nginx 稳定版；EasyExcel 与其他依赖使用固定版本并检查兼容性。

具体小版本和镜像 digest 尚未锁定，须在开发环境先完成依赖解析、SQL 迁移、MCP 工具注册及 RocketMQ 消费联调。本文不提供未经验证即可直接运行的 Compose 文件；实现阶段按实际选定镜像的入口脚本、环境变量和配置格式编写。

## 4. 2G 首次运行资源参数

### 4.1 初始建议

| 组件 | 初始建议 | 说明 |
|---|---|---|
| Spring Boot | `-Xms128m -Xmx384m` | 观测 RSS、非堆、线程数量和 EasyExcel 峰值 |
| NameServer | `-Xms64m -Xmx128m` | 单实例 |
| Broker + Proxy | `-Xms256m -Xmx512m` | Local 模式，覆盖镜像默认大堆配置 |
| MySQL | `innodb_buffer_pool_size=128M` | 最大连接数 30，其他内存缓冲按实测调整 |
| Redis | `maxmemory 128mb`，`noeviction` | 仅数据内存限制，不等于 RSS 上限 |
| Hikari 主池 | maximumPoolSize=10，minimumIdle 建议 2 | 统计、Web、MCP、跳转共用 |
| 导出连接池 | maximumPoolSize=2，minimumIdle 建议 0 | 与主池隔离；合计最大 12 个应用连接 |
| 统计消费线程 | 4，独立缓冲 | 500 条 / 约 1 秒；可配置 |
| 导出线程 | 2，队列 20 | 单用户 1 个活跃任务，每页 5000 条 |
| Nginx | worker_processes=1（建议） | 静态文件、流式代理 |

JVM 最大堆之和已达 1024 MiB，余下 1024 MiB 仍需容纳其他所有开销。此前讨论的 2500 MB 粗估表明全部部署存在明显超配风险；这不是实测值。首次启动不盲目设置过低的容器硬内存限制或任意裁剪直接内存，应观察实际进程峰值后配置。Docker 内存限制与 Xmx、直接内存、mmap 预算需共同考虑。

### 4.2 连接池与正常并发预算

05 文档给出的回源并发 8 是通用初值，与 4 个统计线程和 10 个主池连接同时使用时可能抢占管理请求。部署 profile 建议将跳转 MySQL 回源并发先限制为 3，回源速率上限从 100/s 下调为建议 30/s；4 个统计线程最多同时 4 个事务，其余主池连接留给管理、MCP 和查询。导出单独最多 2 个连接，分页读取结束立即释放。上述为资源约束，不是吞吐承诺；管理侧仍需有限超时及受控并发。

主池获取连接超时采用驱动/框架支持的有限值，SQL、Redis、MQ 超时与业务总预算一致。不要在持有缓存重建锁时等待 MQ 发送；不允许导出占用 Web 请求线程执行重任务。

### 4.3 资源不足的调整顺序

1. 首先查看 `free -h`、`docker stats`、容器日志、OOM 记录与磁盘使用；定位到底是哪个进程或任务占用资源。
2. 停止无关服务，调整默认 JVM 参数、连接池最小空闲连接、线程数量；统计消费者可由 4 降至 2 或 1。
3. 导出线程可降至 1，分页由 5000 降至 1000～2000，限制单任务文件大小；必要时降低消费批次上限。
4. 在磁盘空间足够且服务器允许时，考虑适量 Swap 作为短时缓冲；避免长期换页影响响应，不把 Swap 当物理内存扩容。
5. 仍无法稳定运行，再考虑服务器升级。暂不预先修改业务架构或开发 Redis Stream 替代实现。

## 5. Compose 服务与网络契约

所有服务接入同一私有 Compose 网络；应用使用服务名连接依赖。仅 Nginx 公网映射 80/443；其他服务不公开宿主机端口。

| 服务 | 容器内访问地址（建议） | 说明 |
|---|---|---|
| backend | backend:8080 | Web API、OAuth、MCP、跳转 |
| mysql | mysql:3306 | 仅应用及维护连接 |
| redis | redis:6379 | 仅应用访问 |
| nameserver | nameserver:9876 | Broker 路由发现 |
| broker/proxy | broker:8081 | 5.x gRPC 接入端点，实际端口按 Proxy 配置确认 |
| nginx | 80 / 443 | 80 重定向 HTTPS；443 业务入口 |

Broker 内部通信端口和通告地址必须按选定版本配置。容器内不能把 `localhost` 当其他服务；Proxy/NameServer/Broker 路由地址必须对 Compose 内网客户端可达。Local 模式参考启动形式 `mqbroker --enable-proxy`（实际脚本、参数及模式以镜像版本为准），不额外部署独立 Proxy JVM。应用启动使用 gRPC endpoint，不误将 NameServer 9876 当作 SimpleConsumer gRPC 地址。

Compose 需要配置：固定镜像版本、环境变量/secret 挂载、持久化卷、健康检查、重启策略、日志轮转、合理停止宽限期。depends_on 启动顺序不代表服务已经就绪，应用需处理依赖尚未可用的短时情况；不要无限快速重启。

## 6. MySQL 部署

- 单实例 InnoDB，utf8mb4，连接时区 UTC，业务日期转换由应用负责。保留短码列 ascii_bin 等模块指定排序规则。
- 使用独立业务数据库 `jobb_shortlink`（建议名称）和最小权限业务账号，不使用 root 运行应用。迁移账号/权限按实际迁移方案配置。
- 数据目录持久化；初次初始化按 02 → 03 → 04 → 06 → 07 → 08 的 DDL 依赖顺序执行；版本化迁移脚本进入代码仓库。迁移框架可选，尚未指定。
- 禁止启动时自动删表重建；升级前备份，验证迁移与数据兼容。
- 统计消费依赖唯一键与事务，不能为省资源关闭必要的事务持久化保证。binlog、备份和临时文件留存按磁盘资源配置。
- 大范围统计与导出只使用有界查询及分页，不提前设计分区/分库分表。

## 7. Redis 部署与内存管理

Redis 同时保存可丢弃缓存与安全/正确性相关数据，不能直接启用会任意淘汰 Key 的全局策略。

| 数据 | 规则 |
|---|---|
| `shortlink:bloom:codes:v1` 及配置 | 永不过期，约 17.14 MiB 理论位数组，1000 万容量；不能被普通缓存淘汰 |
| 跳转映射缓存 | 300s + 0～60s 抖动，失效状态 60s，有限有效期取最小值 |
| `auth:revoked:{jti}` | JWT 剩余有效时间；不能因普通缓存淘汰而恢复已撤销会话 |
| `shortlink:mq:consumed:{yyyyMMdd}` | 已提交事件 Hash，日终后 7 天建议 TTL |
| `shortlink:stats:uv:{linkId}:{yyyyMMdd}` | 已持久化 UV Set，日终后 3 天建议 TTL |
| 统计查询缓存 | 10～60s；无须每条事件删除 |
| 限流及锁 | 按业务规则维护，锁不能被普通缓存淘汰 |

建议初始 `maxmemory 128mb`、`maxmemory-policy noeviction`，开启 AOF（everysec 为初始建议）并持久化数据目录。AOF 并非零丢失保证，重写也会产生额外内存和磁盘压力。

在内存压力下优先缩短幂等 Hash、UV Set、统计查询等辅助缓存保留期，或选择性禁用其加速路径；不能清空 Redis 全库，也不能任意删除撤销标记或 Bloom。辅助写入被拒绝时统计以 MySQL 为准；创建短码若 Bloom 无法安全写入则按 04 回滚/拒绝。跳转缓存不可用时受控回源；管理鉴权、撤销与 MCP 限流按对应文档故障策略处理。

Redis 重启/恢复后：检查 Bloom 信任状态，不可信则绕过否定判断并按 04 重建；清理可能恢复为旧版本的跳转映射；若撤销数据可能丢失，轮换 JWT 签名密钥使旧会话失效。Redis 不得暴露公网；启用认证并限制内网访问。缓存状态不视为 MySQL 备份。

## 8. RocketMQ 部署

### 8.1 运行模式

仅 NameServer + Broker/Local Proxy，单 Broker 单副本。保持 5.x SimpleConsumer 方案，不改成 Redis Stream。默认镜像可能使用远超本机预算的 JVM 参数，须确认实际启动命令中生效的 Xms/Xmx；必要时检查容器内进程命令行。Broker 的文件映射、直接内存及日志仍会产生额外开销，不以堆上限推断整个容器内存。

### 8.2 业务资源

| 配置 | 值 |
|---|---|
| Topic | `shortlink-access-event` |
| 消费组 | `shortlink-analytics-consumer` |
| 消息类型 | 普通消息 |
| 消费者 | SimpleConsumer，手动 ACK |
| 发送 | 有界同步确认，总预算建议 100ms，失败仍跳转 |
| 消费批次 | 500 条或约 1s |
| 不可见时间 | 60s 建议值，覆盖批处理及 ACK |
| 重试 | MQ 原生机制，不建立业务补偿表或死信管理平台 |

在启动业务前显式创建/验证 Topic、消费组及消息类型；不依赖生产自动创建。Broker 存储和日志目录持久化。消息含短期原始 IP/UA，保留期限须有限，首次建议以实际磁盘及隐私规则配置（例如 24～72 小时候选），不得无期限堆积。磁盘/内存压力可能导致未消费消息过期，V1 不承诺零丢失。

优先验证本机 Producer → Proxy → Broker → SimpleConsumer → MySQL → ACK 链路。MQ 故障不让有效跳转报错；记录发送失败和消费异常指标，统计页面以已提交结果为准。无公网 Broker/Proxy 端口，维护入口限内网。

## 9. Nginx、域名与 HTTPS

目标域名 `jobb.lol` 指向服务器公网 IP，证书由实际域名控制者申请/续期，私钥通过只读挂载保护。未确认 DNS、域名可用性及证书签发状态，部署时检查，不视为已完成。

| 路由 | 处理方式 |
|---|---|
| `/api/**` | 代理 backend，管理认证与 CSRF 由后端处理 |
| `/oauth2/**`、`/login/oauth2/**` | 代理 backend，OAuth 回调路径保持不变 |
| `/mcp` | 代理 backend，透传 Authorization、Accept 及协议头 |
| `/{8位Base62}` | 优先代理 backend 跳转路由（大小写敏感） |
| `/assets/**` 等 | 静态构建资源 |
| 其他明确前端页面路径 | SPA fallback 至 index.html |

短码路由必须优先于 SPA fallback；前端应避免使用与合法八位短码冲突的顶级路径，必要时登记保留码。所有短链 302 响应禁止缓存，不由 Nginx/CDN 缓存或改写 Location。下载和 MCP 流式响应避免代理缓存及不必要的缓冲，设置有限且合适的超时。保持 MCP SDK 所需请求/响应头，并进行实际客户端联调。

反向代理应覆盖来自公网客户端的伪造转发头，只接受受信代理提供的来源信息。单层 Nginx 场景以连接 IP 构造可信转发信息；若以后增加 CDN，重新配置可信代理链。后端仅信任内部代理，使用固定公开 base URL，不从任意 Host 构造短链接或 OAuth 回调。拒绝未配置 Host。生产同源，禁止任意 CORS。

OAuth 应用配置回调：

```text
https://jobb.lol/login/oauth2/code/github
https://jobb.lol/login/oauth2/code/google
```

具体注册字段及提供方要求在联调时核对。HTTPS 生产 Cookie 必须 Secure；不将本地开发的不安全 Cookie 配置带入生产。MCP 使用独立 Bearer 认证。

## 10. 配置与密钥

以下为部署环境变量契约建议，不是已实现的 Spring 属性绑定；开发时在 application 配置中显式映射，避免变量名称未被实际读取。

```dotenv
APP_PUBLIC_BASE_URL=https://jobb.lol
APP_STAT_TIMEZONE=Asia/Shanghai
SPRING_PROFILES_ACTIVE=prod
DB_HOST=mysql
DB_PORT=3306
DB_NAME=jobb_shortlink
DB_USERNAME=jobb_app
DB_PASSWORD=<由部署方设置>
REDIS_HOST=redis
REDIS_PORT=6379
REDIS_PASSWORD=<由部署方设置>
ROCKETMQ_ENDPOINT=broker:8081
ROCKETMQ_TOPIC=shortlink-access-event
ROCKETMQ_CONSUMER_GROUP=shortlink-analytics-consumer
GITHUB_CLIENT_ID=<由部署方设置>
GITHUB_CLIENT_SECRET=<由部署方设置>
GOOGLE_CLIENT_ID=<由部署方设置>
GOOGLE_CLIENT_SECRET=<由部署方设置>
JWT_SIGNING_KEY=<至少256位随机密钥，编码约定统一>
IP_HMAC_KEY=<独立随机密钥，稳定持久保存>
IP_DATABASE_PATH=/app/data/ipdb
EXPORT_DIR=/app/data/exports
```

只提交 `.env.example`，真实 `.env`、证书、数据库密码、IP HMAC 密钥不进入 Git 或镜像。真实配置最小权限读取（例如宿主机 0600），不要在启动日志中打印。IP HMAC Key 与 JWT Key 独立，不能随意轮换 IP Key，否则跨期 UIP 统计口径会改变。IP 离线数据库文件与 UA 解析库由开发时选定，核查授权、覆盖范围与内存占用；解析失败返回 Unknown，不强制外部 HTTP 查询。

## 11. 文件、磁盘与备份

```text
/opt/jobb-shortlink/
├── docker-compose.yml
├── .env                         # 不提交仓库
├── nginx/
│   ├── conf.d/
│   └── ssl/
├── frontend/                    # 已构建静态文件
├── backend/                     # 应用镜像/部署配置
├── data/
│   ├── mysql/
│   ├── redis/
│   ├── rocketmq/
│   ├── ipdb/
│   └── exports/
└── logs/
```

MySQL、Redis、RocketMQ 与 exports 使用持久化卷或挂载目录；按镜像运行 UID 设置权限。导出目录不暴露给 Nginx 静态路由，后端鉴权后流式下载。EasyExcel 临时文件目录放在有空间的磁盘，不默认使用 tmpfs；`.part` 文件成功关闭后移动为正式文件。文件 24h 清理，失败清理重试，旧任务记录保留。限制导出磁盘用量和单任务大小，实际阈值在确认服务器磁盘容量后配置。

普通访问明细长期保留是当前设计方向，不等于服务器磁盘无限；观察 MySQL 数据、索引、Broker 日志、AOF、导出临时文件及备份的总量。Docker 日志配置大小和文件数量上限（例如 10 MiB × 3 作为建议初值），应用日志轮转且不输出敏感信息。定期备份 MySQL 及必要密钥配置，备份副本避免只存同一块服务器磁盘；Redis 视为辅助存储，但撤销记录恢复需遵守第 7 节；RocketMQ 单副本不提供 HA。备份执行和恢复尚未验证。

## 12. 启动与更新流程

1. 检查 Linux、Docker/Compose、CPU、内存、磁盘、域名及防火墙（SSH 按实际维护需求限制来源）。本地/CI 构建前端静态资源及后端镜像。
2. 写入真实 `.env`，创建持久化目录、证书、Nginx 配置与权限。
3. 启动 MySQL、Redis、NameServer；确认就绪。
4. 启动 Broker + Proxy，创建 Topic/消费组并检查 gRPC 端点。
5. 执行数据库迁移，启动 backend。初始化或重建 Bloom（确认完整后才 READY），清理上次遗留导出任务及临时文件。
6. 启动 Nginx，检查 HTTPS、静态资源、REST、OAuth 回调、短码路由及 MCP。
7. 按第 14 节进行正常功能验收与资源观测。暂不做压测。

上线更新前备份数据库并记录镜像版本、配置和迁移编号；停止旧实例前停止拉取消息、等待在途事务与导出任务有限收尾；未 ACK 消息由 MQ 重投递。只运行一个 backend 实例，避免 07 的启动清理逻辑误处理其他实例任务。更新失败时可回滚应用镜像，但数据库迁移不可随意反向执行，按兼容性和备份处理。

以下命令为未来 Compose 文件完成后的维护方式（不是本次已执行的操作）：

```bash
docker compose config
docker compose up -d
docker compose ps
docker compose logs --tail=100 backend broker
docker stats --no-stream
free -h
df -h
```

禁止使用 `docker compose down -v` 作为普通更新操作，避免删除数据库和消息持久化卷。

## 13. 基础观测与安全

- CPU、RSS、可用内存、Swap、OOM、磁盘空间、容器重启次数；JVM 堆/GC/线程数；MySQL 活跃连接、Redis 内存和拒绝写入；MQ 投递失败/积压、消费批次耗时；导出失败/文件大小。
- Actuator 只在受限内网或认证维护入口暴露必要健康指标，不公开 env、heapdump、configprops 等敏感端点。健康检查区分应用存活及依赖就绪，不因 MQ 短时故障无条件重启可正常跳转的应用。
- 禁止公网访问 MySQL、Redis、NameServer、Broker、Proxy 与直接 backend 端口；仅 Nginx 业务入口。关闭无关组件和默认账号，密钥不写日志。
- 基础限流、输入校验及授权沿用模块设计；不建设独立监控、反作弊或高可用系统。

## 14. 首次部署验收（非压测）

| 编号 | 验收项 | 期望 |
|---|---|---|
| D01 | 所有容器启动 | 无持续重启、无 OOM；各依赖能连接 |
| D02 | HTTPS / SPA | 域名、证书、静态资源和前端深链接正常 |
| D03 | GitHub / Google | 回调可用、Cookie 安全属性正确，首次默认分组唯一 |
| D04 | 短链创建与访问 | 8 位短码、302、no-store，失效返回 404 |
| D05 | 修改目标及停用 | 缓存按双删策略失效，符合最终一致性边界 |
| D06 | MQ 消费 | 消息进入 Topic、消费后明细及统计一致、重复消息不重复计数 |
| D07 | 正常统计查询 | PV/UV/UIP、跨日跨链去重、分组迁移口径正确 |
| D08 | EasyExcel | 小规模功能导出、多批追加、下载权限及清理正确 |
| D09 | MCP | 目标客户端成功连接，只读 Key 拒绝写操作，撤销后拒绝新请求 |
| D10 | Redis 降级 | 可控 MySQL 回源，非可信 Bloom 不误拒绝；管理鉴权遵循故障规则 |
| D11 | MQ 暂时不可用 | 有效跳转继续，日志与统计缺失风险可见 |
| D12 | 重启与持久化 | 已入库数据仍在，Bloom 状态及遗留任务恢复按规则处理 |
| D13 | 资源观察 | 在普通访问、统计和导出并行场景记录资源占用；无持续 OOM/失控换页，若不满足则按第 4 节调参 |

验收仅检查功能及普通并发的正确性、基础资源是否足够；不设 QPS、P99 或百万条导出的性能达标指标，不在本阶段开展压测。

## 15. 待实施确认事项

实际服务器 OS、磁盘容量、现存服务、可用内存、域名 DNS/证书、OAuth 注册凭据、具体依赖与镜像版本、RocketMQ Local 模式启动参数、IP 数据库选型和数据保留政策均待开发部署阶段核实。资源表和配置名均为设计建议，Compose、Nginx 与应用配置尚未编写联调，不能当作已可直接执行的部署交付物。

最终原则：在现有 2 核 2G 上保留 RocketMQ 并先尝试部署，发现实际资源瓶颈后再调整，而不是提前改变已确认的核心方案。
