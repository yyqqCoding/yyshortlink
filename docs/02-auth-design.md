# jobb-shortlink｜登录与鉴权模块设计

> 状态说明：本文是早期 OAuth 探索稿，相关方案已被 [当前已确认方案](00-current-decisions.md) 取代。当前实现只使用单管理员账号密码登录，禁止按本文配置 GitHub/Google OAuth。

- 文档编号：02
- 版本：V1.0
- 状态：业务规则已确认；技术细节为本次设计建议，待实现验证
- 模块：`backend/auth`，依赖 `group` 的初始化服务

## 1. 目标与范围

登录模块负责第三方身份认证、本地账户初始化、登录状态及管理端数据隔离。GitHub OAuth、Google OIDC 登录；首次登录自动注册并创建「默认分组」；本地登录有效期固定 7 天，过期重新登录；每次成功登录同步第三方昵称、头像、邮箱（允许为空）。不支持用户名密码、验证码、找回密码、资料编辑、账户绑定/合并、RBAC、Refresh Token。允许多设备登录；退出只撤销当前登录会话。MCP 使用独立 API Key（详见后续 MCP 文档）。

## 2. 技术选型及部署假设

Spring Boot、Spring Security、Spring Security OAuth2 Client、JWT、MySQL、Redis。V1 为模块化单体。生产建议前端与管理 API 同源，通过反向代理转发 `/api/**`、`/oauth2/**`、`/login/oauth2/**`，统一 HTTPS；本地使用开发代理。短链公开路由 `/{shortCode}` 与管理、OAuth、MCP 路由隔离，具体短码规则在链接文档定义。JWT 鉴权过滤器只作用于管理 API，不进入匿名短链跳转链路。MCP 独立过滤链，仅接受其 API Key，不把 Web Cookie 当作 MCP 凭证。

## 3. 登录流程

```mermaid
sequenceDiagram
    participant B as Browser
    participant A as Auth Service
    participant P as GitHub / Google
    participant D as MySQL
    B->>A: GET /oauth2/authorization/{provider}
    A-->>B: 302 授权地址（state 等）
    B->>P: 授权登录
    P-->>B: 重定向至 callback（code, state）
    B->>A: GET /login/oauth2/code/{provider}
    A->>P: 交换 code，获取并验证身份
    A->>D: 按 provider + provider_user_id 查找
    alt 首次登录
        A->>D: 同一事务创建用户、身份、默认分组
    else 已有用户
        A->>D: 校验状态并同步资料
    end
    A-->>B: Set-Cookie 本地 JWT；302 /dashboard
    B->>A: GET /api/auth/me
    A-->>B: 当前用户资料
```

- GitHub 使用不可变的数字 `id` 转为字符串作为第三方 ID；Google 使用经验证的 OIDC `sub`。不得使用昵称、用户名或邮箱匹配账户。
- Google scope：`openid profile email`；GitHub scope：`read:user user:email`（如需读取非公开邮箱）。GitHub 邮箱优先已验证主邮箱，无法取得则留空。仅请求登录所需权限，不访问仓库等资源。
- GitHub 与 Google 不自动合并账户，即使邮箱相同。资料同步以当前提供方返回的字段为准；昵称缺失时使用提供方登录名或稳定的展示名回退，头像/邮箱可为空。邮箱仅用于展示，不用于鉴权；未验证邮箱不作为可信联系地址。
- Spring Security 处理授权码流程、state 校验；Google OIDC 验证签名、iss、aud、exp、nonce（当请求使用 nonce 时）；启用提供方支持的 PKCE。使用固定回调地址和固定成功跳转路径，不接受任意 URL。
- OAuth 临时授权请求保存在 HttpSession 中（单实例），建议有效期 5 分钟；不作为业务会话。回调后清理临时状态，不保存第三方 access/refresh token 供后续业务使用。管理 API 使用无状态 SecurityContext。
- 拒绝授权、state 无效、身份缺失、提供方异常或本地事务失败时不签发 JWT，跳转固定登录页并返回通用错误码，避免泄漏敏感信息。

## 4. 首次注册及默认分组

由 AuthApplicationService 协调 UserService、IdentityRepository、GroupService；同一 MySQL 事务内创建 `sys_user`、`sys_user_identity` 及默认分组。GroupService 提供 `createDefaultGroup(userId)`，不由 auth 模块直接写分组表。身份联合唯一索引保证并发首次登录不会创建两个有效账户。唯一键冲突导致当前事务整体回滚，在新事务重新读取已注册身份并完成登录。JWT 仅在事务提交后签发；后续登录不重复创建默认分组。默认分组后续是否允许重命名、删除等由 group 文档定义。

## 5. 数据库设计

```sql
CREATE TABLE sys_user (
    id BIGINT NOT NULL AUTO_INCREMENT,
    nickname VARCHAR(100) NOT NULL,
    avatar_url VARCHAR(1024) NULL,
    email VARCHAR(255) NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1正常, 0停用',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    last_login_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_user_identity (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider_user_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_provider_identity (provider, provider_user_id),
    UNIQUE KEY uk_user_id (user_id),
    CONSTRAINT fk_identity_user FOREIGN KEY (user_id) REFERENCES sys_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

V1 每个本地用户只对应一个第三方身份，因此 `user_id` 唯一。未来需要绑定多身份时再迁移此约束。email 不建立唯一索引；用户 ID 使用 BIGINT 自增，无需雪花算法；API 返回 ID 字符串以避免 JavaScript 精度问题。时间统一 UTC 存储，前端展示时转换。用户停用无管理 UI，保留状态供系统管理；管理端认证时校验账户状态（V1 可查询主键，不额外引入用户状态缓存）。

## 6. JWT 与 Cookie

JWT 由平台独立签发，不使用第三方 access token 作为本站登录凭证。HS256，至少 256 位安全随机密钥，从环境变量注入。固定允许算法并验证签名、`iss`、`aud`、`sub`、`iat`、`exp`、`jti`；禁止无签名 token。`sub` 为本地用户 ID 字符串；`jti` 为随机 UUID；`iss=jobb-shortlink`，`aud=jobb-web`；`exp=iat+604800` 秒。令牌不存储邮箱、头像、第三方 token。固定 7 天不滑动续期，不实现 Refresh Token。

生产 Cookie 示例：

```http
Set-Cookie: __Host-jobb_session=<jwt>; Path=/; Max-Age=604800; HttpOnly; Secure; SameSite=Lax
```

不设置 Domain。前端不读取或存储 JWT，不使用 localStorage，也不把 JWT 放入 URL。匿名跳转访客 Cookie 与登录 Cookie 完全独立。开发环境如无法使用 HTTPS，采用单独的开发 Cookie 名及配置，禁止将不安全配置带入生产。

管理 API 使用 CookieCsrfTokenRepository 及与选定 Spring Security 版本兼容的 SPA CSRF 处理；前端通过 `GET /api/auth/csrf` 初始化/更新 CSRF token，并在 POST/PUT/PATCH/DELETE 请求携带约定的 CSRF header。登录和退出后重新获取 token。SameSite=Lax 不是 CSRF 防护的替代品。生产环境不开放任意 CORS Origin；GET 不执行管理端状态变更。

## 7. 退出、撤销与数据隔离

每次登录生成独立 jti，允许多个设备同时登录。`POST /api/auth/logout` 校验当前 JWT 与 CSRF 后，将其 jti 写入 Redis：`auth:revoked:{jti}`，值为 1，TTL 为 JWT 剩余有效期（含配置的时钟容差）；再清除同名、同 Path 的 Cookie。未登录/已过期可清除 Cookie；重复退出应可安全重试。已撤销 token 后续不可使用。Redis 撤销数据启用持久化，避免 eviction；如果 Redis 不可用，管理 API 不放行并返回 503，退出不声称撤销成功。若撤销数据丢失，需轮换 JWT 密钥使所有旧登录失效。公开跳转不依赖 JWT 撤销查询。退出本站不等同退出 GitHub/Google，也不撤销 MCP API Key。

管理接口读取 Cookie，验证 token、检查 Redis 撤销状态、查询用户状态，再设置统一 `CurrentUser(userId, authType)`。MCP API Key 通过独立认证逻辑转换为相同的业务身份。分组、链接、统计、导出所有私有资源必须按当前身份的 userId 做归属校验，不信任客户端提供的 userId。匿名跳转仅查询短链及其可用状态，不查询登录状态。越权资源建议统一返回 404，避免泄露资源是否存在。

## 8. 接口设计

| 方法 | 路径 | 说明 | 认证 |
|---|---|---|---|
| GET | `/oauth2/authorization/github` | GitHub 登录入口 | 否 |
| GET | `/oauth2/authorization/google` | Google 登录入口 | 否 |
| GET | `/login/oauth2/code/{provider}` | OAuth/OIDC 回调 | state 等协议验证 |
| GET | `/api/auth/me` | 当前用户资料 | JWT Cookie |
| GET | `/api/auth/csrf` | 获取 CSRF token/header 约定 | 可在未登录时初始化 |
| POST | `/api/auth/logout` | 撤销当前 JWT 并清理 Cookie | JWT Cookie + CSRF（未登录时可清理 Cookie） |

`GET /api/auth/me` 成功响应示例（HTTP 200）：

```json
{
  "id": "10001",
  "nickname": "demo",
  "avatarUrl": null,
  "email": null,
  "provider": "github"
}
```

退出成功返回 204；无凭证、过期、伪造、已撤销 token 返回 401；CSRF 校验失败或账户停用返回 403（资源归属不匹配按 404 处理）；认证依赖不可用返回 503。登录回调失败重定向 `/login?error=oauth_failed` 等预定义错误码，不暴露原始异常。

## 9. 模块结构（逻辑包，非独立微服务）

```text
auth/
├── controller/       # AuthController: me, csrf, logout
├── config/           # SecurityConfig, OAuth2 client configuration
├── oauth/            # 第三方身份解析、登录成功/失败处理
├── service/          # AuthApplicationService, UserService
├── security/         # JwtService, JwtAuthenticationFilter, CurrentUser
├── entity/           # SysUser, SysUserIdentity
├── repository/       # 用户和身份数据访问
└── dto/              # 用户响应、OAuth 身份对象
```

敏感配置：`GITHUB_CLIENT_ID`、`GITHUB_CLIENT_SECRET`、`GOOGLE_CLIENT_ID`、`GOOGLE_CLIENT_SECRET`、`JWT_SECRET`、`APP_BASE_URL`。生产和本地分别配置 OAuth 应用回调地址；不提交真实密钥，不记录 JWT、OAuth code、第三方 token。登录入口和回调进行基础限流。部署后需验证 GitHub 与 Google 授权端点的实际网络可达性。

## 10. 功能验收（非压测）

- 两种提供方分别首次注册、再次登录；相同邮箱不同提供方不合并；邮箱为空正常登录。
- 并发首次登录只保留一个账户和一个初始默认分组；分组创建失败则用户注册整体回滚。
- 修改第三方资料后再次登录可同步，登录期间不自动刷新资料。
- 第 7 天到期、JWT 篡改、state 错误、CSRF 缺失、停用账户均被拒绝。
- 设备 A 退出后旧 token 无效，设备 B 正常；退出不影响 MCP Key。
- A 用户不能读取或修改 B 用户的分组、链接、统计或导出任务。
- Redis 认证依赖异常时管理接口不放行；匿名跳转不进入登录鉴权流程。

本阶段不做压测，不实现账户绑定、Refresh Token、登录设备管理或登录审计后台。

## 11. 参考资料

- Spring Security OAuth2 Login: https://docs.spring.io/spring-security/reference/servlet/oauth2/login/advanced.html
- Spring Security CSRF: https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html
- Google OIDC: https://developers.google.com/identity/openid-connect/openid-connect
- GitHub OAuth: https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps
- OWASP JWT: https://cheatsheetseries.owasp.org/cheatsheets/JSON_Web_Token_for_Java_Cheat_Sheet.html
