# 郭威：同伴评审准备与可复现审查草稿

日期：2026-12-10。代码核查基准：`main` 提交 `609815a`。

> 状态说明：**本文件为 AI 辅助静态代码审阅草稿，尚未在 GitHub 发布正式评论或 Review，不计作郭威已完成的有效同伴评审。** 供郭威本人阅读源码、验证最小复现并作出独立判断后，选择合适对象在 GitHub 上发布正式评审意见，再将真实链接与作者回应回填至文末表格。

## 候选评审对象一（推荐）：M2 超时补偿的跨模块失权死循环与配置降级边界

- **评审对象**：乔梦涵 M2 多级审批后端（[PR #1](https://github.com/NICERTYU/campus-resource-platform/pull/1)，已于 2026-11-01 合并，提交 `49e8861`）及相关跨模块交互代码（**合并后复核**，不冒充合并前审批）。
- **关联说明**：乔梦涵在 [M2 多级审批](m2-approval.md) 中已明确提示该边界“应与公共层负责人复核”。

### 发现 1（P1，跨模块可靠性与资源锁死风险）：`PROCESSING` 状态超期自动解除在申请人失权后会陷入无限重试

- **代码位置**：
  - [WorkflowService.java](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowService.java) `expireApplication(long id)`
  - [ResourceRestrictions.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java) `restriction(String type, long sourceId, RestrictionInput input)`
  - [OutboxProcessor.java](../backend/workflow-app/src/main/java/cn/campus/workflow/OutboxProcessor.java) `finish(Intent intent, ApiException suppliedError)`
- **触发条件**：
  1. 申请人提交一条两级 M2 教室申请，管理员终审通过时因网络 503/响应丢失进入 `PROCESSING`（`pending_action = 'APPROVE'`，`source_version = 1`），此时资源端可能已建立占用或等待重试。
  2. 在 `approval_deadline` 到期前，管理员停用了该申请人账号或移除了其 `APPLICANT` 角色。
  3. 审批期限到期，`ApplicationExpiryScanner` 触发 `expireApplication()`，以原 `applicant_id` 构造 `owner` 并下发新版本（`source_version = 2`，`active = false`，`action = 'EXPIRE'`）的解除命令。
- **静态推导的预期与实际行为**：
  - **预期**：系统超时自动撤销属于平台补偿动作，不应受原申请人账号随后是否停用/降权的影响，应能释放对应 M2 教室占用并将申请转为 `EXPIRED`。
  - **实际**：`ResourceRestrictions` 仅对“相同版本且参数一致的已提交命令”跳过角色校验；本次解除是新版本 `version = 2`，会执行 `resources.user(input.actorId())` 及 `actor.has("APPLICANT") || actor.has("ADMIN")` 检查，直接返回 **403 `FORBIDDEN`**。随后 `OutboxProcessor.finish()` 因 `m2Retry` 对 `EXPIRE` 无条件为 `true`，不会终止该命令，而是每 5 秒重新置回 `PENDING` 无限重试。结果是**该申请长期滞留 `PROCESSING`、教室占用无法自动解除，且持续占用 `ORDER BY id LIMIT 100` 的重试槽位**。
- **额外连带发现**：`OutboxProcessor.retry()` 扫描条件使用数据库 `CURRENT_TIMESTAMP`，而 `finish()` 写入 `due_at` 使用注入的 `clock.instant().plusSeconds(5)`；在测试或 `E2E_CLOCK` 偏移环境下两者时钟基准不一致，会导致重试延迟失效。
- **建议修复方向（需 M2 与公共层 D 共同确认）**：
  1. 在 `/internal/v1/restrictions/{sourceType}/{sourceId}` 契约中为系统超时补偿（仅限 `active = false`）定义受 `X-Module-Key` 保护的系统解除语义，并在资源审计中记录系统补偿动作而非冒充当前有效的申请人权限；
  2. 在 `OutboxProcessor` 统一时钟来源，按 `due_at, id` 排序并引入指数退避与永久 4xx 告警/人工介入标记；
  3. 补充集成测试：申请人被停用后，`PROCESSING` 超期申请仍能成功解除资源占用并落入 `EXPIRED`。

### 发现 2（关联复核）：确认 M2 配置降级后的存量二级审批权限展示问题

- 复核 [ApprovalPolicy.java](../backend/workflow-app/src/main/java/cn/campus/workflow/ApprovalPolicy.java) 的 `view()` 与 `allowed()`，确认杨臻在 [m2-yz-peer-review.md](m2-yz-peer-review.md) 中指出的问题仍然存在于当前 `main`（`609815a`）：当 `workflow.approval.steps` 从 2 降为 1 时，`allowed(admin, 2, 2, ...)` 仍允许终审白名单审批存量二级申请，但 `view()` 只遍历 `1..steps` 导致前端拿不到第 2 级权限。建议与 M2 组一并排期修复或明示配置约束。

---

## 候选评审对象二（备选）：M1 合并后遗留的双统计口径与双通知入口

- **评审对象**：M1 增量交付合并结果（[PR #3](https://github.com/NICERTYU/campus-resource-platform/pull/3) 与 [PR #7](https://github.com/NICERTYU/campus-resource-platform/pull/7)，合并后复核）。
- **代码位置**：
  - [ResourceService.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceService.java) `statistics()`（`/api/v1/admin/seat-statistics`）与 [Admin.vue](../frontend/src/pages/Admin.vue) “运营统计”标签页；
  - [ReservationStatistics.java](../backend/resource-app/src/main/java/cn/campus/resource/ReservationStatistics.java)（`/api/v1/admin/reservation-statistics`）与 [Statistics.vue](../frontend/src/pages/Statistics.vue) 独立统计页；
  - [Bookings.vue](../frontend/src/pages/Bookings.vue) 同时存在“站内提醒”与“通知事件”两个标签页。
- **具体问题**：
  1. 管理员在侧边栏“空间与运营 → 运营统计”与侧边栏“预约统计”看到的是**两套不同算法的结果**：前者分母按整个查询区间 24 小时计算、维修小时只统计当前 `active` 的 M3 限制（丢失已验收历史维修）且重叠工单直接求和；后者按每日开放时间算容量、保留已解除维修的 `released_at` 并对重叠维修取区间并集。同一系统对同一教室同一日期给出矛盾的利用率和维修影响小时，容易误导运营判断。
  2. 学生在“我的预约”看到“站内提醒”和“通知事件”两个语义重叠的标签页，且取消预约后 `/notifications/mine` 的历史计划提醒在到达 `scheduled_at` 前仍显示 `PENDING`。
- **建议**：期末演示前协调 M1 两位成员统一前端入口（建议保留口径更严谨的 `Statistics.vue` 和统一的站内提醒展示），旧接口如为测试兼容暂时保留，应在界面下线并在契约中注明废弃状态。

---

## 可供郭威核对后发布的评审正文示例（对象一）

> 复核当前 `main`（`609815a`）上 M2 超时补偿与资源端限制协议的交互，发现一个跨模块边界问题：当一条处于 `PROCESSING`（`pending_action=APPROVE`）的申请到达 `approval_deadline` 时，`WorkflowService.expireApplication` 会用原 `applicant_id` 发起新版本（`v+1`，`active=false`）解除命令。如果该申请人此前已被停用或移除了 `APPLICANT` 角色，`ResourceRestrictions` 会因为这是新版本而执行当前角色校验并返回 403；同时 `OutboxProcessor` 对 `EXPIRE` 无条件重试，导致该单每 5 秒死循环且教室占用无法自动释放。这也正好对应 `docs/m2-approval.md` 中提请公共层复核的那条边界。建议我们在内部限制协议中为系统超时解除增加明确的受控系统语义（仅允许 `active=false`），同时统一 `OutboxProcessor` 的时钟源与退避策略，并补一条“申请人停用后超期申请仍能自动释放占用”的跨应用集成测试。

---

## 正式评审记录（待郭威本人完成后填写）

| 字段 | 当前内容 |
| --- | --- |
| 最终选定对象与基准提交 | 待本人确认（建议 PR #1 合并后复核，基准 `609815a`） |
| 本人阅读范围与验证日期 | 待填写 |
| 静态核对 / 最小复现命令与结果 | 尚未由本人独立执行，不填“已完成” |
| GitHub 正式评论 / Review 链接 | 尚无（待本人发布后补填） |
| 队友回复与后续修复 PR/Commit | 待填写 |
| 最终复核结论 | 待完成 |
