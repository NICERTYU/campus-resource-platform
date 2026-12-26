# 公共层 D 归属与治理书面决策记录

日期：2026-12-10（基于 2026-10-16 起执行的 [小组任务书](../校园资源服务平台小组任务书.docx) 与 [技术方案](technical-plan.md) 整理补齐）。

> 状态说明：本记录依据课程任务书 [taskbook.pdf](taskbook.pdf) 第 1 页“公共层 D 归属须形成书面决策记录”的要求整理，如实反映本组已实际采用的职责分工、技术依据与未关闭取舍。文末“组内确认记录”需由六名成员亲自核对并在 PR 或会议中确认后补填，AI 不代签团队共识。

## 一、决策背景与范围

按课程任务书，系统包含 M1（自习座位预约）、M2（整教室预约与审批）、M3（物业报修工单）三个业务模块，以及公共层 D。在本项目中，公共层 D 具体覆盖以下跨模块共享能力与工程基础设施：

1. **身份认证、权限与账号主数据**：登录会话、CSRF 校验、固定角色（`STUDENT`/`APPLICANT`/`ADMIN`/`TECHNICIAN`）、学生注册、管理员账号维护、权限变更后即时注销旧会话，以及面向流程应用的内部身份校验接口 `POST /internal/v1/identity`。
2. **空间与座位主数据**：教室、座位、插座标记、开放时间、预约时长上限、每日教室签到码与操作审计日志。
3. **统一资源占用与跨模块限制裁决**：汇总 M1 个人预约、M2 整室审批占用和 M3 单座或整室维修下架，执行统一教室行锁协议、来源版本墓碑与按来源解除，禁止 M2/M3 直访资源数据库。M2 建立占用遇到明确时段冲突时，资源侧返回 ROOM_OCCUPIED，由流程侧转资源管理员协调。
4. **跨模块可靠调用公共底座**：`workflow-app` 与 `resource-app` 之间的内部协议契约、请求标识透传、幂等落库（`WorkflowWrites`/`ResourceWrites`）及 `OutboxProcessor` 持久化重试机制。
5. **仓库级工程交付与发布基础设施**：双 schema 数据库隔离脚本、CI 质量门禁、Docker Compose 编排、HTTPS 入口与续期、验证制品发布、镜像清理与回退机制。
6. **公共通知边界**：约定站内事件与外部推送的语义边界（当前阶段不以站内状态冒充外部送达）。

## 二、备选方案对比

决定公共层 D 的归属时，项目组围绕**工作量均衡**、**契约治理**、**故障责任归属**和**并发一致性风险**四个维度比较了三种方案：

| 方案 | 做法 | 优点 | 风险与缺点 | 评估结论 |
| --- | --- | --- | --- | --- |
| 方案 A：由 M1 组整体兼任 D | 将 D 全部划归 M1（张子杨、程一帆）承担，因为 D 与 M1 同部署在 `resource-app` | 同一应用内沟通链路短 | 期末阶段 M1 自身需补齐历史复用、提醒通知、运营统计与浏览器验收；再叠加账号、跨模块协议与全组发布会导致工作量严重失衡，且 M2/M3 依赖公共接口易被阻塞 | **不采纳** |
| 方案 B：按子域拆分到 M1/M2/M3 | 空间数据归 M1、审批权限归 M2、限制/发布归 M3 各自修改 | 看似“谁用谁改”，短期无牵头人瓶颈 | 教室行锁、会话校验与限制合并强耦合在 `resource` schema 同一事务协议内；分散修改极易破坏并发互斥、锁顺序或迁移校验和，且跨模块故障时难以界定责任人 | **不采纳** |
| **方案 C：郭威牵头 D 与发布工程 + 透明契约治理（采纳）** | 郭威在完成首版 MVP 基线后，退出三大业务模块的增量包办，专职牵头公共层 D、跨模块可靠性与发布工程，并协同宋诺金完成 M3 联动；公共变更通过接口契约、文档追踪与 CI 门禁透明同步 | 工作量均衡；并发锁与内部契约单一维护人保证一致性；通过代码拆分与自动化测试避免“黑盒个人控制” | 单一牵头人需要通过清晰文档、代码拆分与自动化验证降低总线因子 | **采纳** |

## 三、采纳依据与技术落地

### 1. 运行归属与人员职责解耦

- **运行部署上**：沿用双 Spring Boot 应用（`resource-app` 与 `workflow-app`）及双 PostgreSQL schema（`resource` 与 `workflow`），不因为 D 独立成职责域而强行拆出第三个微服务（避免单台 1.6 GiB 内存华为云服务器额外增加 JVM 内存开销与网络复杂度）。
- **代码边界上**：通过提交 `609815a` 将公共层协调代码从业务服务中显式拆出，使各模块负责人无需通读整个单体文件即可定位职责：
  - 资源侧公共层：[ClassroomOccupancy.java](../backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java)（教室锁与占用查询）、[ResourceRestrictions.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java)（M2/M3 版本化限制）、[ResourceWrites.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceWrites.java)（事务/幂等/审计）、[AccountService.java](../backend/resource-app/src/main/java/cn/campus/resource/AccountService.java)（账号与会话注销）。
  - 流程侧公共层：[WorkflowWrites.java](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowWrites.java)（M2/M3 共享写入与幂等重放）、[RestrictionCommands.java](../backend/workflow-app/src/main/java/cn/campus/workflow/RestrictionCommands.java)（阶段化限制命令）、[OutboxProcessor.java](../backend/workflow-app/src/main/java/cn/campus/workflow/OutboxProcessor.java)（异步重试）、[ResourceClient.java](../backend/workflow-app/src/main/java/cn/campus/workflow/ResourceClient.java)（内部 HTTP 客户端）。

### 2. 契约治理机制

- [接口契约](api-contract.md) 为前后端与跨模块调用的唯一真源；改动接口字段、错误码、状态枚举或幂等键前，先更新契约文档再改代码。
- 依据 [AGENTS.md](../AGENTS.md) 与 [技术方案](technical-plan.md)：涉及公共层 D、跨模块接口、数据库 schema 迁移或 CI/部署配置的变更，须同步更新契约文档与对应测试，并通过 CI `verify` 门禁。
- [需求追踪表](technical-plan.md#期末模块分工与需求追踪) 明确标出 M1、M2、M3、D 的维护范围、数据归属、代码入口与必跑回归，并由 [文档测试](../tests/test_documentation.py) 校验链接有效。

### 3. 故障责任归属与定位协议

跨模块协作最容易在出现 409/503/占用残留时推诿，因此建立按证据链定界的责任矩阵：

| 故障现象 | 首责定界方 | 排查证据链 | 协作方 |
| --- | --- | --- | --- |
| 登录失效、CSRF 拒绝、账号权限/院系错误 | 公共层 D（郭威） | `resource.audit_logs`、`Sessions`、`/internal/v1/identity` 响应与 `requestId` | 触发调用的业务组 |
| M1 并发重复预约、签到窗口、违约或统计口径 | M1 组（张子杨、程一帆） | `resource.reservations`、`seat_slots`、`violations`、[ReservationNotifications](../backend/resource-app/src/main/java/cn/campus/resource/ReservationNotifications.java)、[ReservationStatistics](../backend/resource-app/src/main/java/cn/campus/resource/ReservationStatistics.java) | 涉及教室锁/限制冲突时协同 D |
| M2 审批流转、节点白名单、revision 冲突、期限计算 | M2 组（乔梦涵、杨臻） | `workflow.classroom_applications`、`application_history`、`ApprovalPolicy` | 涉及占用写回时协同 D |
| M3 工单状态、返修/改派、超时升级、评价权限 | M3 业务（宋诺金） | `workflow.repair_orders`、`repair_history`、`repair_escalations`、`repair_reviews` | 涉及维修下架/恢复时协同 D |
| 申请或工单滞留 `PROCESSING`、远端超时/丢响应、限制未释放或误释放 | 公共层 D（郭威）牵头，调用方共同复核 | 三段核对：业务表 `pending_action`/`last_error` → `workflow.outbox` 版本与状态 → `resource.restrictions` 版本与 `active`/`released_at` | M2 或 M3 负责人 |
| CI 失败、镜像构建、HTTPS 证书、测试/生产发布与回退 | 发布工程（郭威） | GitHub Actions 日志、服务器 `current`/`verified`/`previous` 与 `migrations-*.txt` | 变更引入方 |

## 四、已知取舍与待关闭的公共层边界

遵循“未完成事项必须留在追踪表中，不得隐藏或伪装完成”的原则，以下公共层取舍与边界明确登记如下：

1. **固定角色枚举 vs 动态自定义角色（课程任务书附件 1 第 1.2 条）**：当前实现采用固定四角色（`STUDENT`/`APPLICANT`/`ADMIN`/`TECHNICIAN`）与 M2 审核人白名单配置，未实现后台自由新建自定义角色与权限表。取舍理由为首版及期末优先保证并发占用、跨模块可靠性、账号安全与可重复部署的确定性；后续若扩展细粒度“教室管理员/运营管理员”，应通过新增 `roles`/`role_permissions` Flyway 迁移平滑演进。
2. **外部通知推送边界**：M1 在资源应用内负责预约提醒的生成、去重与本人查询。M1 维护独立的邮箱验证、订阅与 SMTP 投递。D 提供登录身份、CSRF 和部署配置入口。发件凭据仅传入资源应用，邮箱不进入公共用户模型。SMTP 接受与本人收件分别核实，微信渠道未接入。
3. **M2 超时自动解除在申请人失权时的 403 边界（已修复）**：[M2 多级审批](m2-approval.md) 此前提请公共层复核该边界；现已在内部限制契约中增加受 `X-Module-Key` 保护的 `systemRelease` 语义（仅限 `M2` 且 `active=false`），系统超期补偿解除不再受原申请人停用/失权阻断，并同步在 `OutboxProcessor` 中统一应用 `Clock` 与指数退避重试。
4. **单台华为云服务器的多环境共享风险**：测试与生产共用单台宿主机时存在资源与故障域共享风险；实际云主机仅验证了单套测试环境（1.6 GiB RAM + 2 GiB swap），不能宣称已完成双环境并发负载容量认证。

## 五、组内达成一致方式与确认记录（待成员核对）

分工原则于 2026-10-16 通过 [小组任务书](../校园资源服务平台小组任务书.docx) 向全员发布，并在各模块后续并行开发（PR #1 至 #7）中按此边界协作。本书面决策记录由 AI 汇总已有文档与代码实况起草，**以下确认表须由各成员实际阅读并确认后填写日期与意见**：

| 成员 | 所属模块组 | 是否确认本决策方案与故障定界 | 确认方式（PR 评论 / 会议日期） | 补充意见 |
| --- | --- | --- | --- | --- |
| 郭威 | 公共层 D / M3 协作 | 待本人确认 | 待填写 | 待填写 |
| 张子杨 | M1 后端与运营数据 | 待确认 | 待填写 | 待填写 |
| 程一帆 | M1 前端与浏览器验收 | 待确认 | 待填写 | 待填写 |
| 乔梦涵 | M2 后端与数据库迁移 | 待确认 | 待填写 | 待填写 |
| 杨臻 | M2 前端与权限验收 | 待确认 | 待填写 | 待填写 |
| 宋诺金 | M3 工单业务与评价 | 待确认 | 待填写 | 待填写 |
