# 张子杨：M1 交付与验证记录

以下为 2026-11-05 历史核查，最新结果见[本次验证](#2026-12-20-本地验证)。核查日期：2026-11-05（北京时间）。代码基准：main提交 `7a9eef36a390c15aa3862d7b95883c9e8e1cf5ce`。本文由AI根据真实提交、代码及GitHub记录整理，供本人核对；不代签个人验收。

## 个人范围与协作边界

小组任务书分配给张子杨的主责是M1后端规则与运营数据：历史复用、提醒通知、运营统计及相关回归。原MVP中的搜索、预约、签到、违约和跨模块资源限制属于既有基础，不重新登记为本人从零实现的成果。

[PR #3](https://github.com/NICERTYU/campus-resource-platform/pull/3)提交了后端、迁移、测试、契约和部分页面接入。前端包含 [Bookings.vue](../frontend/src/pages/Bookings.vue) 与 [Admin.vue](../frontend/src/pages/Admin.vue) 的增量；程一帆负责的前端完善及浏览器验收应在此基础上协作，不重复归属相同成果。页面教室筛选、异常反馈、窄屏和增量e2e的下一步分工仍需双方确认。

本次文档整理只修正文档顺序、完成边界和证据，不修复下表业务缺口，不创建新业务迁移，不宣称已有人工评审。

## 需求到实现与验证

接口的唯一公共约定继续维护在 [接口契约](api-contract.md)，验收目标见 [M1后续交付验收](acceptance.md#m1-后续交付验收)。本表补充个人范围及实际证据，不复制另一套接口定义。

| 需求 | 实现位置 | 已有验证与当前结论 |
| --- | --- | --- |
| M1-F01 历史复用 | [ResourceController.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceController.java)的reuse入口；[ResourceService.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceService.java)的reuse调用既有reserve；[Models.java](../backend/resource-app/src/main/java/cn/campus/resource/Models.java)的ReuseRequest；Bookings.vue | [ResourceIntegrationTest.java](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java)中的historicalReservationCanBeReusedOnlyByOwnerAndSchedulesNotifications覆盖本人复用、事件创建和非本人拒绝；新增路径的冲突、边界及专门浏览器验收尚不完整 |
| M1-F02 提醒通知 | ResourceService的scheduleNotifications/processNotifications及取消通知插入；[TimeoutScanner.java](../backend/resource-app/src/main/java/cn/campus/resource/TimeoutScanner.java)；[原远端V4迁移](../backend/resource-app/src/main/resources/db/migration/V4__m1_follow_up.sql)及[本地事件V5扩展](../backend/resource-app/src/main/resources/db/migration/V5__m1_follow_up.sql)；Bookings.vue通知列表 | notificationProcessingIsIdempotentAndStatisticsAreAdminOnly覆盖开始前提醒事件重复处理；已提供事件和站内查询，尚未接入外部发送，不能认定推送需求完整验收 |
| M1-F03 运营统计 | ResourceController的statistics入口；ResourceService的statistics；[types.ts](../frontend/src/lib/types.ts)的SeatStatistic；Admin.vue | 同一集成测试验证统计教室数、座位数及服务层管理员权限；尚缺统计数值与历史维修验证、页面教室筛选、接口HTTP403和增量e2e |

V4属于resource应用的独立schema/迁移历史，与workflow应用同名版本不冲突。未来结构修复应新增迁移，不回改已经执行的V4。

2026-11-15整合补充：用户确认目标数据库使用远端resource V4，因此本地分支原样保留该V4，用V5扩展类型约束以兼容程一帆的站内提醒。原本地V4移入历史资料，不参与Flyway执行。当前整合结果与验证见[合并记录](upstream-merge-20261115.md)。

## 提交、合并与CI证据

| 记录 | 说明 |
| --- | --- |
| [0463ffb](https://github.com/NICERTYU/campus-resource-platform/commit/0463ffb18a9670ac80c56c0ed1fcb32e58e15c60) | M1后续实现、V4、测试、接口文档及页面 |
| `ead4a92`、`0db0387` | 后续通知时间参数类型修正与页面格式统一；可在PR #3提交列表核查 |
| `d2d4970`、`98f12c3` | 同步已合并主分支与整合公共文档，不能将带入的M2/M3代码算作本人新增实现 |
| [PR #3](https://github.com/NICERTYU/campus-resource-platform/pull/3) | 2026-11-05 10:53:40合入main；合并提交`60f93784e605e8bb02beb3a309cc9ac3e9ade8ed` |
| [运行41957127747](https://github.com/NICERTYU/campus-resource-platform/actions/runs/41957127747) | PR提交`98f12c381ccce9bcc1d30e94742cba5d750c9866`的verify成功；PR部署任务按条件跳过 |
| [运行41958241093](https://github.com/NICERTYU/campus-resource-platform/actions/runs/41958241093) | 包含PR #3及PR #5的main提交`7a9eef3`：verify、测试环境实际安装和HTTP冒烟成功；生产步骤跳过 |

PR的verify覆盖文档、后端PostgreSQL/HTTP及前端检查、真实HTTP、网络故障与重启恢复、数据库账号隔离、Chromium和部署镜像构建。这些是对应版本的流水线证据，不是本人电脑全量运行的证据，也不是所有新需求均有专项测试的证明。不累计不同版本的测试数量。

11月1日记录的本地全量验证未完成是当时情况；11月5日CI结果是后续证据。测试环境部署成功不等于生产发布、回退或每个M1新功能均已完成线上人工验收。

## 可复核的验证方法

以下是复核入口，不宣称本次文档整理执行了全部命令：

- 文档：`python -B -m unittest discover -s tests -p test_documentation.py -v`，检查链接和索引。
- 项目检查：`./scripts/test.sh`，需要Java 21、Node 24及Docker/PostgreSQL测试环境。
- 后端：在backend中运行`./mvnw -B verify`。
- 前端：在frontend中运行`npm ci`、`npm run format:check`、`npm run test`和`npm run build`。
- 真实HTTP、故障恢复、数据库隔离和浏览器验证的环境变量及启动方式，以 [部署说明](deployment.md) 和 [CI配置](../.github/workflows/ci.yml) 为准。缺少外部环境而跳过的测试不能计为通过。

现有 [来源解除破坏性验证脚本](../backend/resource-app/scripts/mutation-probe.py) 属于基线工程证据，不冒充张子杨已独立完成的M1增量破坏性验证。

## 2026-12-20 本地验证

本次基于 `origin/main@7da7bf8`。前序 [PR #3](https://github.com/NICERTYU/campus-resource-platform/pull/3)、[PR #6](https://github.com/NICERTYU/campus-resource-platform/pull/6) 和程一帆的 [PR #7](https://github.com/NICERTYU/campus-resource-platform/pull/7) 均已合并。[主分支流水线](https://github.com/NICERTYU/campus-resource-platform/actions/runs/48505162761) 只证明基线通过。本节更新前文的历史缺口。

| 追踪项 | 本次结果 | 可复核证据 |
| --- | --- | --- |
| M1-F01、F01-A | 沿用本人终态检查和 reserve 的锁及校验。再次预约同一时段的另一座位会被拒绝，首尾相邻可以成功。列表契约已明确省略分类返回全部，仅接受 current/history。 | [集成测试](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java) 中的 reuseRejectsOverlappingBookingsButAcceptsAdjacentOnes、historyReuseRevalidatesM2AndM3Restrictions 和分页测试 |
| M1-F02-A | [通知处理](../backend/resource-app/src/main/java/cn/campus/resource/ReservationNotifications.java) 统一处理计划与站内事件。10:00 开始，10:12 启动只生成未签到提醒，10:15 才扫描则不补发两条过期提醒。实际违约、取消通知与释放同事务，维修免责不写违约。 | restartSkipsExpiredPlanAndPublishesOnlyLiveReminder、startAndDeadlineAreExclusiveForLateScans、checkedInAndMaintenanceCancelledReservationsDoNotReceiveFalseNoShowEvents。沿用 V4/V5 唯一约束，无新迁移 |
| M1-F03-A/B | [统计接口](../backend/resource-app/src/main/java/cn/campus/resource/ReservationStatistics.java) 共用开放时间、启用容量和维修并集。12:00 至 13:00、12:30 至 13:30 合计 1.5 教室小时，24 座对应 36 座位小时。两座 08:00 至 10:30 共 5 座位小时，签到预约占 0.5 小时则使用率为 10%。 | operationalStatisticsUseFullCountsClippedHoursAndMergedMaintenance、seatReportClipsCapacityAndExcludesExpiredPendingWithoutWaitingForScanner。当前配置回算，不追溯座位变动；同一来源只保留现有的起止记录 |
| M1-F03-C | 管理页增加教室筛选，按结束日次日零点截断；日期或教室变化清空旧数据。时段查询与自然日查询均限制 31 天，使用更长区间的旧调用方需调整。 | seatStatisticsRequireAdminAndFilterByRoomOverHttp、[管理页组件测试](../frontend/src/tests/admin-audit.test.ts)、[自然日统计页真实浏览器流程](../frontend/e2e/m1-live.spec.ts) |

### 验证方法与实测结果

- Windows，JDK 21，PostgreSQL 17 独立回环实例。用 `CAMPUS_TEST_PG_URL`、`CAMPUS_TEST_PG_USER`、`CAMPUS_TEST_PG_PASSWORD` 选择临时库，在 backend 运行 `mvnw.cmd -B verify`。resource-app 64 项、workflow-app 52 项通过，无跳过。
- 仓库根目录执行 `python -X utf8 backend/resource-app/scripts/m1-mutation-probe.py`。[脚本](../backend/resource-app/scripts/m1-mutation-probe.py) 在邮件功能加入前的临时副本删除重叠校验、放宽开始时刻边界、取消维修并集。三条断言分别捕获未抛错、SKIPPED 变 SENT、36 变 48。恢复后 3 项通过，不另计入后端总数。
- Node 24，按锁文件安装。Prettier 检查、`vitest run`（137 项）、`vue-tsc --noEmit`、`vite build` 通过。Windows 工作区格式检查按本机换行风格执行。
- 双应用 JAR、Vite、独立 PostgreSQL 账号，按 CI 固定资源应用时钟。运行 `python -B -m unittest discover -s tests -p test_system_http.py -v` 通过 13 项，Playwright 以本地 Chrome 执行 `m1-` 通过 8 项，其中 7 项 fixture、1 项真实预约闭环。网络恢复 6 项和数据库隔离 4 项通过，临时测试入口将 Docker 内的 psql 换为本机 psql，保留原业务断言。未验证容器镜像或部署。

### M1-F02-A 邮件推送增量

本节更新上文 V4/V5 阶段的通知范围。学生通过[邮箱设置](../frontend/src/components/ReservationEmail.vue)验证后，三类新站内事件可触发邮件。[V6 迁移](../backend/resource-app/src/main/resources/db/migration/V6__reservation_email.sql)保留旧记录，[投递器](../backend/resource-app/src/main/java/cn/campus/resource/ReservationEmailDispatcher.java)在事务外发信。发件配置、收件验证与中断风险见[部署说明](deployment.md#预约邮件提醒)。

- 后端执行 `mvnw.cmd -B verify`，资源应用 70 项、流程应用 52 项通过。新增 6 项邮件集成测试可在 backend 下运行 `mvnw.cmd -pl resource-app "-Dtest=ResourceIntegrationTest#email*" test`。使用真实 PostgreSQL 和[本地 SMTP 收件端](../backend/resource-app/src/test/java/cn/campus/resource/TestSmtpServer.java)，覆盖验证码归属、过期和限流，三类邮件、重复扫描、拒收、重启、过期任务、解绑和签到后的跳过。
- 前端 Vitest 139 项通过，格式、类型检查与构建通过。临时本机 SMTP 与 Chrome 联调在 375 像素宽度完成验证码收取、绑定、预约前邮件、状态刷新和解绑。未向外部邮箱发信，尚未验证生产发件账户和实际收件。
- 本轮重新验证了 13 项真实 HTTP、6 项网络恢复、4 项账号隔离及 8 项 M1 浏览器测试（7 项 fixture 和 1 项真实预约流程），沿用上文的本机 PostgreSQL 与 Chrome 环境。工程检查发现的 23 项依赖外部环境的测试即前述 HTTP、网络恢复及账号隔离测试，不重复计算。
- [破坏性测试脚本](../backend/resource-app/scripts/m1-mutation-probe.py) 新增邮件失败重试检查。临时副本把重试终止条件从第 3 次改为第 2 次，预期 SMTP 收件端的尝试次数断言失败。恢复后再次运行全部 4 个用例。

## M1-F03 单座维修统计修正

沿用资源应用 V7 的 `restrictions.seat_id`，不修改历史工单。整室工单覆盖当前全部启用座位。单座工单只计对应的启用座位。同一座位上多张工单及整室工单的重叠时间只计算一次。教室维修小时仍按教室内有任一维修的时段取并集。

回归入口为 [ResourceIntegrationTest](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java)。24 座教室单座维修 2 小时应计 2 座位小时。混合样例中 10 时至 11 时两座分别受影响 1 小时和半小时，11 时至 12 时整室维修，12 时至 12 时半还有一座维修。合计 26 座位小时，教室维修时长 2.5 小时。开放前的时间不计，停用座位按当前配置排除。旧版未记录座位的工单仍按整室统计。

## 剩余事项与验收出口

- M1-QA 的本地回归和受控破坏已完成。远程 CI、生产发布和回滚需另行取得证据。
- M1-PROCESS 已取得本人本次代码核对确认，尚需非主责成员评审、本人正式评审链接及作者回应。见[评审准备](m1-zzy-peer-review.md)和[AI 协作与工程伦理](m1-zzy-ai-ethics.md)。个人论文和历史冲突复核由本人完成。
