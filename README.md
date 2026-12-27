# JOBB 短链接平台

当前决策与历史规划的优先级见 [当前已确认方案](docs/00-current-decisions.md)。模块规划文档中与该方案冲突的内容已经过时。

JDK 17、Spring Boot 3.5.7、MyBatis-Plus、MySQL、Redis、RocketMQ 5.3.2、Spring AI 1.1.0 和 EasyExcel。

前端采用无运行时依赖的原生 JavaScript，静态构建，无需安装前端依赖。界面包括登录、分组、链接管理、数据洞察、导出中心和 API Keys。

## 构建

使用现有 JDK 17 和 Maven。本项目已在本机 Maven 3.6.1 完成打包，无需安装本地服务。

```powershell
mvn -f backend/pom.xml package
node frontend/build.mjs
```

构建后可使用 `python deploy/package-release.py` 生成包含完整可执行 JAR 和前端资源的发布包，不包含凭据。具体发布状态必须以服务器健康检查和业务核对为准。

发布包中的 `RELEASE-ID` 为版本标识。将压缩包解压到服务器 `/opt/jobb-shortlink/releases/incoming-<RELEASE-ID>/`，在该目录执行 `bash install-incremental-release.sh <RELEASE-ID>`。安装器校验摘要和入口类，备份当前应用及网页，再重启并等待健康检查，失败时尝试回滚。此流程保留数据库和消息数据。

## 当前部署

服务器地址由运维环境指定，应用目录 `/opt/jobb-shortlink`，服务名 `jobb-shortlink`。
Caddy 托管前端并转发后端。MySQL 和 Redis 使用 Docker Compose，RocketMQ 使用独立 systemd 服务。
后端只监听回环地址。所有凭据保存在服务器权限为 600 的 `.env` 文件中，禁止提交。

使用单管理员账号密码登录，不开放注册。首次启动通过 `ADMIN_INITIAL_USERNAME` 和 `ADMIN_INITIAL_PASSWORD` 创建账号，初始化后数据库内的密码散列为准。已有账号不会因修改初始化环境变量而重置密码。Web 侧栏可修改密码，修改后已有 Web 会话失效。密码使用 BCrypt，登录带 CSRF 和短期失败限流。可选配置 GitHub OAuth：管理员登录后在账户菜单绑定 GitHub，之后可使用 GitHub 登录；未配置 `GITHUB_OAUTH_ENABLED`、`GITHUB_CLIENT_ID`、`GITHUB_CLIENT_SECRET` 时不会显示入口。
不再采集或统计业务访问 IP，不包含 GeoIP、UIP、IP 排行、地域和运营商维度。网络地址仅用于短期安全限流，不写入访问事件。

## 维护

```bash
systemctl status jobb-shortlink rocketmq-namesrv rocketmq-broker
journalctl -u jobb-shortlink -n 80 --no-pager
cd /opt/jobb-shortlink && docker compose -p jobb-shortlink -f runtime-compose.yml ps
```

V2 数据库迁移将初期占位表保留为 `legacy_v1_*`，正式业务使用设计文档中的新结构。
原始明细保留90天，聚合与去重记录持续保留。导出文件完成后24小时清理。

完整交付状态和已知差距见 `docs/11-delivery-status.md`。编译成功和健康检查通过不代表全部业务完成验收。

## 性能与压测

[2026-12-27 性能专项总结](docs/21-performance-summary.md) 汇总了热点短链跳转、统计去重、中文搜索修复和 JVM 内存优化，包含各轮生产对账、延迟分位数、回退指引与尚未验证的容量边界。
