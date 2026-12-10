# 郭威：公共层 D、M3 协作与发布工程交付记录

整理日期：2026-12-10。代码基线：`main` 提交 `609815a`（`Separate repair workflow and shared resource coordination`）。

> 边界声明：本文由 AI 依据 Git 提交历史、仓库源码、测试及既有文档整理，供郭威本人核对与补充，不代签本人逐行审阅、不伪造尚未发生的生产发布或同伴评审结论。

## 一、个人职责与分工边界

依据 [小组任务书](../校园资源服务平台小组任务书.docx) 与 [公共层 D 决策记录](layer-d-decision.md)：

- **首版 MVP 基线阶段（2026-10-10 至 2026-10-15）**：郭威完成了仓库初版 MVP、双应用架构、PostgreSQL 双 schema 隔离、基础并发/跨模块联动、公开仓库整理、云测试部署、HTTPS 证书续期以及学生自助注册与管理员账号管理。
- **期末并行交付阶段（2026-10-16 起）**：不再包办 M1/M2/M3 的业务页面与增量规则；新增工作聚焦于：
  1. **跨模块可靠性与 M3 协作**：跨模块限制命令版本重放修复（含操作者后续停用场景）、M3 业务与公共协调层拆分、模块分工与需求追踪固化；
  2. **公共层 D 治理与质量门禁**：CI 质量门禁维护、仓库范围与文档完整性自动化测试、规则文件固化；
  3. **发布工程与回退机制**：受控 SSH 发布传输、公网 HTTPS 冒烟验证、通过公网校验后确认发布与保留 5 套应用镜像、`rollback.sh` 回退与锁保护。
- **明确不重复归属他人成果**：M1 历史复用/通知/统计（张子杨、程一帆）、M2 多级审批与前端权限矩阵（乔梦涵、杨臻）、M3 超时升级/评价/返修改派及 SSH 传输初版改进（宋诺金）均不计入本人期末新增实现。

## 二、需求到实现与验证映射

公共接口定义统一维护在 [接口契约](api-contract.md)，全项目模块追踪见 [技术方案](technical-plan.md#期末模块分工与需求追踪)。下表列出郭威主责范围的实现入口与回归测试：

| 追踪范围 | 关键行为与实现位置 | 自动化验证入口 | 当前状态 |
| --- | --- | --- | --- |
| D-AUTH / T08, T16–T21 | 登录、CSRF、学生注册、管理员账号分页维护、当前及最后管理员保护、权限/密码变更后即时注销旧会话、按角色筛选维修员：[AuthController.java](../backend/resource-app/src/main/java/cn/campus/resource/AuthController.java)、[AccountService.java](../backend/resource-app/src/main/java/cn/campus/resource/AccountService.java)、[Sessions.java](../backend/resource-app/src/main/java/cn/campus/resource/Sessions.java) | [AccountIntegrationTest.java](../backend/resource-app/src/test/java/cn/campus/resource/AccountIntegrationTest.java)、[accounts.spec.ts](../frontend/e2e/accounts.spec.ts)、[test_database_boundary.py](../tests/test_database_boundary.py) | 已实现并经多次 CI 验证 |
| D-COORD / T02, T04, T05, T09, T15, M3-04 | 教室行锁、来源版本墓碑、按来源解除、失权操作者已提交命令的幂等确认、M3 业务与公共协调层拆分：[ClassroomOccupancy.java](../backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java)、[ResourceRestrictions.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java)、[ResourceWrites.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceWrites.java)、[WorkflowWrites.java](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowWrites.java)、[RestrictionCommands.java](../backend/workflow-app/src/main/java/cn/campus/workflow/RestrictionCommands.java)、[RepairOrderService.java](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairOrderService.java)、[RepairOrderController.java](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairOrderController.java) | [ResourceIntegrationTest.java](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java)、[WorkflowIntegrationTest.java](../backend/workflow-app/src/test/java/cn/campus/workflow/WorkflowIntegrationTest.java)、[test_network_recovery.py](../tests/test_network_recovery.py)、[test_system_http.py](../tests/test_system_http.py)、[来源解除破坏脚本](../backend/resource-app/scripts/mutation-probe.py) | 已实现；M2 超时补偿 403 边界与 Outbox 时钟/退避待进一步优化 |
| D-CI / 仓库门禁与文档检查 | 多阶段 GitHub Actions 流水线、文档链接与模块映射检查、仓库敏感文件范围守卫、项目级 `AGENTS.md`：[ci.yml](../.github/workflows/ci.yml)、[test_documentation.py](../tests/test_documentation.py)、[test_repository_scope.py](../tests/test_repository_scope.py)、[AGENTS.md](../AGENTS.md) | `python3 -m unittest discover -s tests -v`、`./scripts/test.sh` | 已实现；本轮补充规则与文档校验 |
| D-RELEASE / HTTPS、发布、确认、清理与回退 | 宿主机 TLS 与 6 小时自动续期、SSH 验证制品安装、公网 HTTPS 冒烟、确认后保留 5 套应用镜像、回退锁保护：[nginx.conf.template](../deploy/https/nginx.conf.template)、[reload-nginx.sh](../deploy/https/reload-nginx.sh)、[install-verified-release.sh](../scripts/install-verified-release.sh)、[remote-install.sh](../deploy/remote-install.sh)、[smoke-release.sh](../scripts/smoke-release.sh)、[confirm-release.sh](../deploy/confirm-release.sh)、[rollback.sh](../scripts/rollback.sh) | [test_deployment.py](../tests/test_deployment.py)、[test_https_deployment.py](../tests/test_https_deployment.py)、[test_release_transport.py](../tests/test_release_transport.py)、[test_remote_install.py](../tests/test_remote_install.py)、[test_wait_health.py](../tests/test_wait_health.py) | 云测试发布已多次运行；生产审批发布、自动备份、tag 与线上回退实演待完成 |

## 三、关键提交与可核查证据

仅登记可从 Git 历史及已有文档直接核查的提交与运行记录，不累计不同版本的测试数量，不将历史提交的 CI 结果套用到后续提交：

| 提交 | 日期 | 变更摘要 | 备注 / 核查状态 |
| --- | --- | --- | --- |
| `c3e04e1`..`18830bf` | 2026-10-10 | 首版 MVP 设计、双应用实现、测试与初版验收记录 | 历史基线，详见 [实现与验证记录](implementation.md) |
| `03bae50`..`5751168` | 2026-10-15 | 公开仓库范围检查、SSH 输入隔离、云测试部署、浏览器 UUID 修复与 HTTPS 续期 | 详见 [部署文档](deployment.md) 与 [实现与验证记录](implementation.md) |
| `20444b3` | 2026-10-15 | 学生注册与管理员账号管理、V3 大小写不敏感索引、并发会话注销、派单角色筛选 | 本地 166 项全量验证见 [实现与验证记录](implementation.md#2026-10-15学生注册与账号管理) |
| `f7723d6` | 2026-11-23 | 修复已提交限制命令在操作者停用后的重放确认；引入公网检查确认与回退镜像保护 | 含 `test_network_recovery.py`、`test_release_transport.py`、`test_remote_install.py` 回归；直推 `main`，待补合并后双人复核 |
| `9b243a6` | 2026-11-23 | 将服务器确认发布后的镜像保留策略调整为保留最近 5 套应用镜像 | [云测试发布记录 45142345040](https://github.com/NICERTYU/campus-resource-platform/actions/runs/45142345040) 已登记在 [技术方案](technical-plan.md#公共层-d-与发布工程)；直推 `main`，待补复核 |
| `87b8250` | 2026-11-24 | 在 `technical-plan.md` 固化期末模块分工与需求追踪表并加入 `test_documentation.py` 校验 | 直推 `main`，待补复核 |
| `609815a` | 2026-12-02 | 将工单流转（`RepairOrderService`/`RepairOrderController`）与共享协调层（`ResourceRestrictions`/`ClassroomOccupancy`/`ResourceWrites`/`WorkflowWrites`/`RestrictionCommands`）拆分，同步更新 `mutation-probe.py` | 16 文件重构；直推 `main`，待核对对应 GitHub Actions `verify` 链接并补双人复核 |

## 四、可复核验证命令

```bash
# 1. 文档、工程边界、双后端 PostgreSQL/HTTP 及前端测试与构建
./scripts/test.sh

# 2. 受控破坏性验证（将按来源解除改为整室解除，断言必须失败，随后自动恢复并通过）
python3 backend/resource-app/scripts/mutation-probe.py

# 3. 真实双应用 HTTP、网络故障/重启恢复与数据库账号隔离（在另一终端运行 ./scripts/dev.sh 后执行）
CAMPUS_BASE_URL=http://127.0.0.1:5173 PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests -p test_system_http.py -v
CAMPUS_BASE_URL=http://127.0.0.1:5173 CAMPUS_NETWORK_TEST=1 PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests -p test_network_recovery.py -v
CAMPUS_DB_TEST=1 PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests -p test_database_boundary.py -v
```

> 注：未设置 `CAMPUS_BASE_URL`、`CAMPUS_NETWORK_TEST=1` 或 `CAMPUS_DB_TEST=1` 时，外部环境用例会明确 `skipped`，不可将跳过项计为通过。

## 五、剩余事项与验收出口

下表保留当前未闭环的真实缺口与风险，作为期末展示前的收口清单：

| 编号 | 缺口与风险 | 下一步与验收出口 | 责任 / 协作 |
| --- | --- | --- | --- |
| GW-PROC-01 | 仓库尚未创建版本 tag（`git tag -l` 为空） | 为验收/生产版本打附注 tag（如 `v1.0.0-rc1`），记录对应变更并在 `/actuator/info` 或发布记录中可追溯 | 郭威 |
| GW-PROC-02 | `f7723d6`、`9b243a6`、`87b8250`、`609815a` 直推 `main` 缺双人 PR 评审；本人尚未在 GitHub 发布正式同伴评审 | 本轮起改为分支 + PR；组织至少 2 名成员对公共层变更执行合并后/合并前复核，并在 GitHub 完成 [同伴评审草稿](d-gw-peer-review.md) 中的真实评审 | 郭威 + 全组 |
| GW-REL-01 | 生产审批发布、发布前自动 `pg_dump` 备份、全新环境部署及线上回退尚未完成真实环境演练并留痕 | 演练完整生产发布与回退链路，加固 [rollback.sh](../scripts/rollback.sh) 健康/冒烟检查并清理云主机 `incoming/` 与旧 `releases/` 目录，将真实 Actions 链接回填 [实现与验证记录](implementation.md) | 郭威 |
| GW-TECH-01 | M2 超时自动解除在申请人失权时触发 403 且 `OutboxProcessor` 持续重试；`OutboxProcessor` 混用 `Clock` 与 `CURRENT_TIMESTAMP` 且缺少指数退避 | 评审并实现系统补偿解除语义、统一时钟源、按 `due_at, id` 排序与退避告警，补充真实集成测试 | 郭威 + 乔梦涵 |
| GW-TECH-02 | `workflow-app` 审计日志表只写不读，[nginx.conf](../deploy/nginx.conf) 路由 `/api/v1/audit-logs` 无后端实现；容器 Nginx 覆盖上游 `X-Request-Id` 与 `X-Forwarded-Proto` | 补齐流程审计分页查询接口与前端切换、修正 Nginx 透传并统一两应用 `X-Request-ID` 规则 | 郭威 |
| GW-TECH-03 | `ResourceService.availability`、`allUsers` 与 `AccountService.list` 存在 N+1 查询；M1 合并后存在双统计口径与双通知入口；登录接口暂无失败限流 | 批量化查询消除 N+1；协调 M1 收敛前端统计与通知展示；评估补充登录限流或保留在风险说明中 | 郭威 + M1 组 |
