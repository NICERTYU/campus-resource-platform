# 项目开发规则与 AI 协作约定（AGENTS.md）

本文件随代码库版本管理，固化校园资源服务平台的架构边界、契约治理、测试门禁与 AI 协作规则。所有面向本仓库的开发与审阅任务均须遵守以下约束，无需在每次对话中重复声明。

## 核心交付纪律

- 每次改动完成后，都必须创建一个对应的 Git commit，以便后续追踪和回滚。
- 每次改动后，都必须编写或更新相关测试，并在交付给用户前，确保所有测试和验证全部通过。

## 架构与数据边界

- **双应用与双 Schema 隔离**：`backend/resource-app`（8081，`resource` schema，承载公共层 D 与 M1）与 `backend/workflow-app`（8082，`workflow` schema，承载 M2 与 M3）使用独立数据库账号与权限。严禁跨 schema 直访对方业务表，严禁在数据库事务内发起跨应用网络调用。
- **跨模块内部协议**：流程应用只能通过 `/internal/v1/*` 并携带 `X-Module-Key` 调用资源应用；公共入口 Nginx 严禁暴露 `/internal/` 和 `/actuator/` 路径。
- **统一占用裁决与锁协议**：资源可用性由资源应用统一裁决（[ClassroomOccupancy.java](backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java)、[ResourceRestrictions.java](backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java)）。影响可用性的写操作必须获取目标教室行锁并在锁内重新校验，按 `(source_type, source_id, version)` 幂等执行；解除限制只能解除指定来源，不得误清其他来源。
- **状态与时间诚实性**：业务时间以服务端为准，统一使用校园时区 `Asia/Shanghai` 和半开区间 `[startTime, endTime)`；客户端时钟仅作展示提示，不得自行改写服务端状态。跨应用写操作未获远端确认前保持 `PROCESSING`，不得伪报成功或已释放；站内事件不得冒充短信、邮件或微信已送达。
- **敏感数据最小化**：密码与签到码仅以哈希落库，含密码的请求指纹使用服务端密钥 HMAC；响应、审计日志、幂等表、文档与公开仓库严禁包含明文密码、会话 Cookie、私钥、`.local/` 运行数据或非 `.env.example` 环境配置（受 [仓库范围测试](tests/test_repository_scope.py) 约束）。

## 契约、数据库演进与文档同步

- **契约先行**：修改公开或内部 HTTP 字段、状态枚举、错误码或幂等规则前，先更新 [接口契约](docs/api-contract.md) 并确认向后兼容性，再改实现与测试。
- **版本化迁移**：数据库结构变更必须通过 Flyway 版本化脚本提交（`backend/*/src/main/resources/db/migration/`）。禁止手工改库，禁止篡改已发布迁移文件及其校验和；必须保证空库一次性重放成功且旧库升级保留既有数据。种子数据与业务数据分离且可重复执行（[seed.sh](scripts/seed.sh)）。
- **文档登记**：新增项目文档统一放入 `docs/` 并在 [文档索引](docs/README.md) 登记；修改架构、分工或验收状态时同步更新 [技术方案](docs/technical-plan.md)、[公共层 D 决策记录](docs/layer-d-decision.md) 及对应交付记录，提交前通过 [文档完整性测试](tests/test_documentation.py)。

## 分支、评审与人机协作边界

- **分支与合并**：日常任务使用 `feature/<成员缩写>-<任务编号>` 分支，经 Pull Request 且通过 CI `verify` 门禁后合并；禁止将公共层、跨模块协议、schema 迁移或 CI/部署变更直接推送到 `main`。普通任务至少 1 名非主责成员评审，公共层、跨模块、schema 和 CI 变更至少 2 名成员评审。
- **代码冲突**：代码冲突必须由相关成员人工决策与处理，严禁交由 AI 自行自动合并。
- **先方案后实现**：将非平凡任务委派给 AI 前，应先明确范围、约束、备选方案与验收标准。AI 生成的 SQL、权限判定、并发锁、异常与重试路径须经人工阅读与验证后才能提交。
- **证据诚实性**：测试计数按独立用例据实记录，禁止把跳过的外部环境用例、fixture 测试或历史提交的 CI 结果冒充当前提交的全量通过；AI 不得伪造人工审阅结论、同伴评审签字或尚未执行的线上生产发布记录。

## 标准验证与发布要求

- **常规全量检查**：`./scripts/test.sh`（执行 Python 文档与工程测试、双后端 Maven `verify` 与真实 PostgreSQL 集成测试、前端格式检查、Vitest、类型检查及生产构建）。
- **文档与工程边界快速检查**：`PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests -v`。
- **真实测试原则**：禁止用 H2 等内存数据库替代 PostgreSQL 测试，禁止用 mock 或前端双请求替代双应用真实 HTTP 联调与故障恢复测试（[test_system_http.py](tests/test_system_http.py)、[test_network_recovery.py](tests/test_network_recovery.py)、[test_database_boundary.py](tests/test_database_boundary.py)）。关键业务与权限规则应可通过受控破坏脚本（如 `mutation-probe`）证明“破坏实现时断言必然失败”。
- **发布可追溯**：仅部署通过 CI `verify` 的已验证提交制品，禁止在服务器临时改代码；验收与生产发布须创建可追溯的 Git tag，生产发布须人工审批并在发布前完成数据库备份（详见 [运行与部署](docs/deployment.md)）。
