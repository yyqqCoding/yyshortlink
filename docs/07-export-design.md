# 07 — 大数据量导出设计

- 项目：jobb-shortlink
- 版本：V1.0
- 状态：业务方案已确认；技术参数为初始建议，尚未编码验证
- 前置文档：02-auth-design.md、03-group-design.md、04-link-design.md、06-analytics-design.md

## 1. 模块定位与范围

导出模块将已有访问明细或聚合统计结果转换为可下载的 Excel 文件。统一复用 AnalyticsQueryService 的授权及查询口径，不参与事件消费，不修改统计数据。

| 功能 | V1 |
|---|---|
| 单链接/分组访问明细 | 支持 |
| 指定日期范围、统计结果导出 | 支持 |
| Excel 格式 | XLSX，使用 EasyExcel |
| 异步任务、历史任务、已处理行数 | 支持 |
| Web/MCP 发起及查询 | 支持 |
| 自定义模板、断点续写、分布式调度、对象存储 | 不做 |

本模块不引入新的 MQ Topic 或中间件。采用独立线程池、MySQL 游标分页、EasyExcel 分批写入和本地文件目录。

## 2. 业务规则

- 管理接口需要登录，MCP 调用由统一 CurrentUser 提供身份；禁止客户端指定 userId。
- 单链接和分组互斥指定；校验资源所属用户。逻辑删除的链接仍可导出历史数据。
- 创建任务时固定授权的 linkId 列表、时间范围、统计类型、文件列及排序。分组内包括逻辑删除但仍归属于该组的链接。后续分组迁移不改变已提交任务范围。
- 时间口径与统计模块一致：业务时区 Asia/Shanghai，持久化查询边界转换为 UTC，使用左闭右开区间。累计查询结束时间固定为提交时刻，不滚动变化。
- 明细导出只包含已提交到 MySQL 的数据，不等待 MQ 消费完成。
- V1 不承诺数据库严格快照：任务开始时固定 `maxLogId` 作为高水位，后续每页限制 `id <= maxLogId`。自增 ID 可能先分配后提交，因此早分配、晚提交的记录仍可能出现或错过；迟到消息也可能不在结果内。界面展示任务创建时间、导出执行时间和此口径。聚合报表使用短事务读取已提交数据，不保证与另一份明细文件完全一致。
- 分组明细按 linkId、access_time、id 顺序输出，避免对全部链接执行大范围全局排序；文件中明确链接标识。与 Web 明细的全局时间排序不同。
- 单用户最多 1 个 PENDING/RUNNING 任务；成功文件保留 24 小时，任务记录保留供历史查看。失败可重新提交，不做自动断点恢复。

## 3. 技术架构

```mermaid
flowchart TD
    A[Web / MCP] --> B[ExportApplicationService]
    B --> C[校验权限并固定查询条件]
    C --> D[MySQL export_task PENDING]
    D --> E[独立导出线程池]
    E --> F[RUNNING]
    F --> G[MySQL 游标分页]
    G --> H[EasyExcel 批量写入临时文件]
    H -->|下一页| G
    H -->|全部完成| I[关闭 writer 并发布文件]
    I --> J[SUCCESS]
    F -->|失败| K[FAILED]
    J --> L[授权下载]
    J --> M[定时清理 EXPIRED]
```

请求线程仅提交任务，不生成 Excel。每个任务由一个工作线程执行，不在每个任务内创建子线程。文件写入期间不持有数据库长事务。

## 4. 数据库设计

```sql
CREATE TABLE export_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    export_type VARCHAR(32) NOT NULL,
    query_params JSON NOT NULL COMMENT '固定链接范围及查询条件',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    exported_rows BIGINT NOT NULL DEFAULT 0,
    file_path VARCHAR(512) NULL COMMENT '服务端相对路径',
    file_size BIGINT NULL,
    error_message VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    expire_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    active_user_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN status IN ('PENDING','RUNNING') THEN user_id ELSE NULL END) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_active_user (active_user_id),
    KEY idx_user_created (user_id, created_at, id),
    KEY idx_status_expire (status, expire_at),
    CONSTRAINT chk_export_status CHECK (status IN
        ('PENDING','RUNNING','SUCCESS','FAILED','EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

该表是用户可查看的业务任务，而不是独立 MQ 消费记录。唯一索引通过允许多个 NULL 的方式保证单用户最多一个活跃任务，正常并发下不需要 Redis 锁。

`export_type`：ACCESS_LOGS、STATISTICS。`query_params` 示例：

```json
{
  "scopeType": "GROUP",
  "scopeId": "10001",
  "linkIds": ["10086", "10087"],
  "startUtc": "2026-12-01T16:00:00Z",
  "endUtc": "2026-12-13T16:00:00Z",
  "timezone": "Asia/Shanghai",
  "reportSections": ["overview", "trend", "distribution", "ipRank"]
}
```

数字 ID 在 JSON 中用字符串表示。统计报表的 sections 可省略并采用默认集合。任务状态只允许 PENDING → RUNNING → SUCCESS/FAILED，或 PENDING → FAILED；SUCCESS → EXPIRED。

## 5. 异步执行与普通并发控制

| 参数 | 建议初值 |
|---|---|
| 核心/最大线程数 | 2 / 2 |
| 队列容量 | 20 |
| 拒绝策略 | AbortPolicy |
| 单用户活跃任务数 | 1 |
| 明细分页大小 | 5000 |
| 文件有效期 | 完成后 24 小时 |

使用命名线程工厂和独立 `ThreadPoolExecutor`，禁止使用 CallerRunsPolicy（避免 Web 请求线程执行大文件任务）。先提交创建任务的数据库事务，再提交 Runnable；线程池拒绝时将任务更新为 FAILED，接口返回 503 与 taskId，允许用户重新创建。活跃用户唯一约束冲突返回 409。

工作线程通过条件 UPDATE 将 PENDING 改为 RUNNING；受影响行数为 1 才执行。进度按批次更新，可每隔数秒合并写入。避免为了百分比提前扫描大表 COUNT(*)，前端仅展示状态和已处理行数。

单实例运行时，启动阶段将上次遗留的 PENDING/RUNNING 标记失败并清理临时文件，不自动续写。若将来多实例部署需重新设计任务归属，不直接复用此启动逻辑。

导出数据库查询使用单独的小连接池（初始最多 2 个连接）或等价并发限制；所有连接池总容量须适配 MySQL。每页查询完成即释放连接，文件写入不占用连接。任务状态写入为短事务。正常关闭时停止接收新任务，给予正在执行的任务有限完成时间。

## 6. 游标分页

复用 `link_access_log.idx_link_access (link_id, access_time, id)`。单链接按时间正序导出，首批省略游标条件：

```sql
SELECT id, link_id, access_time, ip_masked,
       country, province, city, browser, os, device,
       carrier, network, source_domain
FROM link_access_log
WHERE link_id = :linkId
  AND access_time >= :startUtc AND access_time < :endUtc
  AND id <= :maxLogId
  AND (access_time > :lastTime
       OR (access_time = :lastTime AND id > :lastId))
ORDER BY access_time ASC, id ASC
LIMIT :batchSize;
```

游标使用实际返回的最后一行 `(access_time,id)`，不可按时间单字段分页。分组导出按照固定的 linkIds 排序逐个执行，切换链接时重置游标。禁止使用 OFFSET 深分页、一次查全量、SELECT *。可使用 EXPLAIN 核对索引路径，但本阶段不要求压测。

## 7. EasyExcel 写入

一个任务创建一个 ExcelWriter；循环读取、转换 DTO、写入、释放批次引用。单 Sheet 最多 1,048,576 行（含表头），V1 每 1,000,000 条数据切换 Sheet；若批次跨界则按剩余容量拆分。空结果仍生成带表头的有效文件。

```java
// 示意代码：具体 API 以锁定的 EasyExcel 版本为准
try (ExcelWriter writer = EasyExcel.write(tempFile, AccessLogExportDTO.class).build()) {
    int sheetNo = 0;
    long rowsInSheet = 0;
    WriteSheet sheet = EasyExcel.writerSheet(sheetNo, "明细-1").build();
    for (Long linkId : linkIds) {
        Cursor cursor = null;
        while (true) {
            var rows = queryNextBatch(linkId, cursor, maxLogId, 5000);
            if (rows.isEmpty()) break;
            cursor = Cursor.from(rows.get(rows.size() - 1));
            for (var slice : splitForSheetCapacity(rows, rowsInSheet)) {
                if (rowsInSheet == 1_000_000) {
                    sheet = EasyExcel.writerSheet(++sheetNo, "明细-" + (sheetNo + 1)).build();
                    rowsInSheet = 0;
                }
                writer.write(toExportDtos(slice), sheet);
                rowsInSheet += slice.size();
                updateProgressIfDue(slice.size());
            }
        }
    }
}
// writer 完成关闭后才能发布文件和标记 SUCCESS
```

实现时为 `splitForSheetCapacity` 编写单元测试，确保跨 Sheet 的余量处理无漏行。避免全量自动列宽、逐单元格样式创建等高开销操作。ID 按字符串写入以免 Excel 数值精度损失；用户提供的内容以文本单元格输出，不生成公式或外部链接。

明细列：短链接 ID/短码（从已授权元数据映射取得）、访问时间、脱敏 IP、国家、省份、城市、浏览器、系统、设备、运营商、网络、来源域名。默认不导出原始 IP、ip_hash、内部 event_id、ingest_batch_id、visitor_id、完整 UA 等内部字段。统计报表按总览、趋势、分布及 IP 排行等 Sheet 输出，沿用统计模块精确去重规则，不直接累加每日 UV/UIP。

EasyExcel 官方仓库已归档，按确认的选型继续使用，锁定与 JDK 兼容的依赖版本并检查依赖漏洞；不声称已完成兼容性或安全测试。

## 8. 文件存储与下载

```text
data/exports/{userId}/{taskId}.xlsx.part
data/exports/{userId}/{taskId}.xlsx
```

使用独立目录及 Docker Volume，目录不暴露为静态资源。先写临时文件，关闭 writer 后在同一文件系统移动为最终文件，再记录文件大小、相对路径、完成时间、expire_at 并置 SUCCESS。移动失败则标记 FAILED。任务失败删除临时文件；启动时清理遗留临时文件及非 SUCCESS 的孤立最终文件。限制服务磁盘空间、文件路径及单任务大小；具体上限作为部署配置，尚未确定。

下载时再次认证并校验任务所属用户、SUCCESS、有效期及文件存在。服务端生成路径，禁止直接接受客户端文件路径。使用 `Content-Disposition: attachment`、正确 XLSX MIME 类型、流式响应及 `Cache-Control: no-store`。不将完整文件读取到 JVM byte[]。过期或已清理返回 410；不属于当前用户返回 404。

定时扫描过期任务，先禁止新下载并将状态改为 EXPIRED，再删除文件；删除失败记录日志并后续重试。文件过期不删除任务历史。清理与正在下载的文件按操作系统文件句柄行为处理，不能承诺跨过期边界的下载一定成功。

## 9. 接口契约

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/exports | 提交任务，返回 202 和 taskId |
| GET | /api/exports | 分页查询当前用户任务 |
| GET | /api/exports/{id} | 查看状态、已处理行数、失效时间 |
| GET | /api/exports/{id}/download | 授权下载 |

请求示例：

```json
{"exportType":"ACCESS_LOGS","groupId":"10001","startDate":"2026-12-01","endDate":"2026-12-13"}
```

日期参数在业务时区按包含首尾日期解释，转为 UTC 左闭右开范围。累计/预设范围需在提交时解析为固定边界。响应示例：

```json
{"taskId":"12001","status":"PENDING","exportedRows":0}
```

详情响应可附带 `downloadUrl`（仅 SUCCESS 且未过期，仍需授权）。失败信息仅包含可公开的业务原因，不暴露磁盘路径、SQL 或堆栈。前端建议每 2–3 秒轮询，终态停止轮询。

MCP 复用 ExportApplicationService：`export_statistics` 提交任务，`get_export_status` 查询任务；可选 list_export_tasks 留待 MCP 设计。工具返回任务 ID 和可在已登录控制台下载的地址，不在模型上下文返回百万行或 Excel 二进制，不把 API Key 放在 URL。客户端直接下载的鉴权方式由 08-mcp-design.md 确定。

## 10. 代码结构

```text
export/
├── controller/ExportController
├── service/ExportApplicationService
├── worker/ExportWorker
├── query/ExportQueryService
├── writer/EasyExcelExportWriter
├── storage/LocalExportFileStorage
├── config/ExportExecutorConfig
├── task/ExportFileCleanupTask
├── repository/ExportTaskRepository
├── entity/ExportTask
└── dto/
```

## 11. 功能验收（不包含压测）

- 单链接、分组、指定日期范围和空结果均可生成正确 XLSX。
- 未登录、跨用户查询/下载、非法范围拒绝；删除链接历史仍可导出。
- 提交时固定分组成员，任务运行中迁移链接不改变范围。
- 同时间戳多行不重复、不漏行；超过单 Sheet 阈值正确切换；ID 无精度丢失。
- 同一用户并发提交仅一个活跃任务；队列满不占用 Web 请求线程执行导出。
- 任务成功后才可下载；失败原因可查且清理临时文件；重启遗留任务不长期显示 RUNNING。
- 过期文件不可下载，定时清理且保留任务记录。
- 访问明细脱敏、文本单元格安全、禁止路径穿越；统计报表与统计服务口径一致。
- 导出采用分页查询、独立线程池和流式下载，不在应用内一次性加载所有数据。

## 12. 不做与后续事项

不做 MQ 导出队列、分布式调度、对象存储、断点续写、CSV 备用格式、自动重试平台和压测。前序 06 文档末尾提到 CSV 是早期候选，本次以用户确认的 EasyExcel/XLSX 为准。参数为建议初始值；严格快照、资源配额、依赖版本及兼容性尚未验证。

下一份文档：`08-mcp-design.md`。
