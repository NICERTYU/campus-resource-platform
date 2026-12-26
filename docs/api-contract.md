# MVP 接口契约

外部接口前缀 `/api/v1`，JSON 使用 camelCase。错误为 `{code, message, requestId}`，状态码遵循技术方案。列表直接返回数组；预约、违约、申请、工单与操作日志支持 `page`（从1开始，默认1）、`pageSize`（默认50，范围1至200），按稳定时间/ID倒序分页，越界参数400。个人预约列表另支持 `statusGroup=current|history`，省略参数返回全部状态，显式传入其他值返回400。筛选在分页前执行。空间选择列表首版上限200条。所有时间使用带偏移 ISO 8601，校园时区 Asia/Shanghai。浏览器同源 Cookie 登录，写请求携带 `X-CSRF-TOKEN`，可携带 `Idempotency-Key`（同用户、动作、键重复返回原结果，同键不同内容409）。幂等结果在首版永久保留，暂无自动清理；资源请求键最大150字符，流程请求键最大128字符。

## 资源应用（8081）

- `GET /auth/csrf` → `{token, headerName}`，先取得匿名会话的 token；登录后重新取 token。
- `POST /auth/login` `{username,password}` → 用户；`GET /auth/me` → 用户；`POST /auth/logout`。
- `POST /auth/register` `{username,password,displayName,department}` → 201 用户，不自动登录。匿名调用仍需先取得CSRF token；角色固定为STUDENT，院系仅CS或ART。用户名3至32位、英文字母开头，只含字母/数字/下划线，保存为小写且登录/唯一性不区分大小写；姓名去除首尾空白后1至120字符；密码至少8个Unicode字符且UTF-8编码不超过72字节。注册成功后返回登录页，不在URL或响应中携带密码。重复用户名409，无效参数或试图授予其他角色400。
- 用户：`{id,username,displayName,department,roles}`。角色 `STUDENT,APPLICANT,ADMIN,TECHNICIAN`。多角色按已授予的角色合并权限。个人预约、签到、取消、复用、个人预约记录、违约记录、提醒与故障上报仅限 STUDENT，缺少角色返回 403。教室申请人仍可查询座位可用性。
- `GET /classrooms` → `[{id,name,building,floor,department,openTime,closeTime,enabled,seatCount}]`。
- `GET /classrooms/{id}/repair-seats` → `[{id,label}]`，学生可查询本院系可访问教室的启用座位，不依赖预约时段。
- `GET /seats/availability?classroomId=&startTime=&endTime=&hasPower=` → `[{id,classroomId,label,hasPower,available,restrictionTypes}]`，不可用不泄露他人资料。
- `POST /reservations` `{seatId,startTime,endTime}`；`GET /reservations/mine`；`POST /reservations/{id}/cancel`；`POST /reservations/{id}/check-in` `{code}`。
- `POST /reservations/{id}/reuse` `{startTime,endTime}` → 使用本人历史预约的座位发起一条新的预约；服务端重新校验时间、权限、开放时间、冲突和维修/审批限制，不复制原预约状态。
- 预约：`{id,seatId,seatLabel,classroomId,classroomName,startTime,endTime,status,checkInDeadline,checkedInAt,cancelReason}`，状态 `PENDING,CHECKED_IN,CANCELLED,NO_SHOW,COMPLETED`。
- `GET /reservations/email` → 本人的 `{available,enabled,maskedAddress}`，如 `{"available":true,"enabled":true,"maskedAddress":"s***@example.org"}`。available 表示已配置 SMTP，enabled 表示已验证订阅。未绑定时 maskedAddress 为空。仅 STUDENT 可管理自己的邮箱，写操作均需 CSRF，不接收用户 ID。
- `POST /reservations/email/code` 请求 `{"email":"student@example.org"}`，SMTP 接受验证邮件后返回 204。每账号及目标邮箱每分钟最多一次，超限 429。邮箱格式错误 400，已有绑定须先停用（409），未配置或发送失败 503。验证码有效 10 分钟，最多验证 5 次。该操作使用发送频率限制，不回放验证码。
- `POST /reservations/email/verify` 请求 `{"code":"123456"}`，校验当前账号最近一次请求。错误、过期或已使用返回 400，成功返回邮箱设置。只对验证后新产生的站内事件投递。`DELETE /reservations/email` 停用并清除绑定，重复操作均返回 204。上述操作不在通用幂等表存储邮箱或验证码。
- `GET /notifications/mine?page=1&pageSize=50` → 本人计划通知数组 `[{id,reservationId,type,scheduledAt,status,deliveredAt}]`；通知类型为 `PRE_START_REMINDER`、`NO_SHOW_WARNING`、`CANCELLED_NOTICE`，status为PENDING/SENT/SKIPPED。用户取消预约后，两种通知列表均在分页之前排除该预约，待处理计划与待发邮件立即跳过。已处理记录保留用于追溯，历史预约仍可查询。签到后未到期的计划也立即跳过。同一预约和类型只产生一条事件，启动补扫和重复扫描遵守同一规则。仅待签到预约在 [开始前15分钟, 开始) 和 [开始后10分钟, 签到截止) 生成对应站内提醒，错过窗口或已签到、取消的计划记为 SKIPPED，deliveredAt 为空。例如 10:00 的预约在 10:12 首次扫描，开始前提醒跳过，只产生未签到提醒。到 10:15 实际转为 NO_SHOW 时记录一次取消通知，维修免责不产生违约通知。SENT表示已处理为站内可查询事件，不表示短信、邮件或微信送达。该接口与下文 `/reservations/notifications` 分别按事件类型过滤，互不混入另一种响应格式。
- `GET /violations/mine` → 数组；管理端 `GET /admin/users`，`GET /admin/check-in-codes`，`GET /admin/audit-logs`，`GET/PUT /admin/settings`（`{maxReservationHours}`），`POST /admin/classrooms`，`PUT /admin/classrooms/{id}`，`POST /admin/classrooms/{id}/seats`，`PUT /admin/seats/{id}`。
- 签到码由管理员每天为每教室设置，`PUT /admin/check-in-codes/{classroomId}` `{code}`，存储摘要，查询只返回已设置的教室及日期。演示初始化设置当天码 `246810`。
- `GET /admin/seat-statistics?from=&to=&classroomId=` → 按教室返回 `seatCount,reservedHours,usedHours,utilizationRate,cancelledCount,noShowCount,maintenanceHours`；仅ADMIN可访问，统计范围为带偏移的 ISO 8601 半开区间 [from,to)，最长31天。例如 from=2026-10-12T09:30:00+08:00、to=2026-10-12T11:00:00+08:00（URL 中 + 编码为 %2B）。取消与未签到按相交记录计数。按当前启用教室、座位和上海开放时间计算容量；reservedHours 计未过签到截止的待签到及已签到、已完成预约，usedHours 只计后两类的预约时长，均裁剪至查询与开放区间。utilizationRate 为 usedHours 除以开放座位小时，零容量返回 0，不能据此推断个人实际在场时长。maintenanceHours 为开放时间内截至当前的 教室内有任一 M3 维修的小时数（含单座、整室及已解除工单，同时维修多个座位时只计算一次时间）。

### 管理员账号管理

以下接口仅限ADMIN；账号不提供硬删除，停用后保留预约、申请、工单和审计历史。

- `GET /admin/accounts?page=1&pageSize=20&query=` → 账号数组，包含已停用账号。按用户名/姓名过滤后按ID升序分页，pageSize范围1至100，query最多120字符。
- `POST /admin/accounts` `{username,password,displayName,department,roles,enabled}` → 201 账号。角色为非空的 `STUDENT/APPLICANT/TECHNICIAN/ADMIN` 集合，enabled必填；院系可为空，非空时最多80字符。用户名、姓名及密码规则同注册。
- `PUT /admin/accounts/{id}` `{displayName,department,roles,enabled}` → 更新后的账号，用户名不可修改。
- `POST /admin/accounts/{id}/password` `{password}` → `{success:true}`，管理员为目标设置新密码。
- 账号为 `{id,username,displayName,department,roles,enabled}`；任何账号接口均不返回密码或密码摘要。密码仅以BCrypt存储；包含密码的幂等请求指纹使用服务端密钥HMAC，幂等结果和审计不保存明文密码。
- 不能停用自己的账号或移除自己的ADMIN角色，必须保留至少一个启用的管理员。修改角色、院系、启停状态或密码后使目标账号已有登录失效；只改姓名保留会话。重新登录后使用新权限，重放同一幂等请求不会再次注销新会话。
- 派单使用 `GET /admin/users?role=TECHNICIAN`，只返回启用的维修人员；按角色筛选不受其他学生账号数量影响。原无role接口仍为兼容的人员选择列表，新账号管理必须使用分页的 `/admin/accounts`。

## M1 页面联调补充（CYF）

以下为程一帆页面所需的最小资源应用支持，新增接口，不改变原预约接口。详细验收、统计口径与人工待办见 [M1 交付](m1-cyf-delivery.md)。

- `POST /reservations/{id}/reuse` `{startTime,endTime}` → 新预约。示例：`{"startTime":"2026-11-06T10:00:00+08:00","endTime":"2026-11-06T11:00:00+08:00"}`。仅STUDENT复用本人终态记录（CANCELLED/NO_SHOW/COMPLETED），原记录不改；服务端从原记录取seatId，忽略客户端自报归属，复用原预约的完整校验、锁与幂等机制。旧日期必须重新选择；过去/非整点/超30天/超时长400，无权限403，当前记录/停用/占用409，不存在404。失败保留确认框与真实请求编号，禁止自动改时间或重放。
- `GET /reservations/notifications?page=1&pageSize=50` → 本人站内事件数组，倒序分页。`{id,reservationId,classroomName,seatLabel,type,createdAt,notificationStatus,emailStatus}`，type为STARTING_SOON（开始前15分钟内）、CHECK_IN_REMINDER（开始后10分钟至15分钟内）、NO_SHOW_CANCELLED（实际未签到取消）。示例：`{"id":1,"reservationId":10,"classroomName":"知行101","seatLabel":"A01","type":"STARTING_SOON","createdAt":"2026-11-06T09:45:00+08:00","notificationStatus":"AVAILABLE","emailStatus":"QUEUED"}`。V4 创建通知表，V5 扩展站内事件，V6 增加邮件投递字段，每预约每类型最多一次，重复扫描不重复插入；不补发已错过窗口的提醒。emailStatus 为 NOT_REQUESTED（未订阅或历史事件）、QUEUED（排队或等待重试）、SENDING（处理中）、ACCEPTED（SMTP 接受，非送达或已读）、SKIPPED（已失效）或 FAILED（重试耗尽）。AVAILABLE只表示站内可查询，不代表邮件/微信/短信或浏览器推送已送达。页面时钟只显示签到窗口提示，不自行取消预约或伪造通知；到期等待服务端刷新确认。
- `GET /admin/reservation-statistics?startDate=2026-11-01&endDate=2026-11-07&classroomId=1` → `{startDate,endDate,rows:[{classroomId,classroomName,reservationCount,cancelledCount,noShowCount,maintenanceCancelledCount,bookedSeatHours,capacitySeatHours,maintenanceSeatHours,utilization}]}`。仅ADMIN；classroomId可省略，日期为上海自然日、含首尾，最多31天。计数按预约开始日归属，小时按查询窗口与每日开放区间裁剪。bookedSeatHours仅计有效PENDING（尚未过签到截止）、CHECKED_IN、COMPLETED；utilization=bookedSeatHours/capacitySeatHours，为预约占用率，不等于实际到场率。capacity按当前启用教室/座位及开放时间，不追溯历史配置；maintenanceSeatHours 按当前启用座位分别合并整室及本座位的 M3 维修区间再求和，同一座位重叠不重复计数，不同座位分别累计。单座维修 2 小时计 2 座位小时，24 座整室维修 2 小时计 48 座位小时。已解除取 releasedAt，仍生效只统计至服务端当前时间，无容量时为 0。无容量时utilization为null。返回聚合数据，不包含学生身份。筛选失败清空旧结果，不用本页预约条数充当全量统计。

## 流程应用（8082）

M2 初审 approve 自动检查并占用资源。POST /classroom-applications/{id}/refer 仅限第一级，需 comment 说明协调原因并携带 revision。明确的时段占用冲突（内部 409 ROOM_OCCUPIED）或主动转协调均返回申请，PENDING/currentStep=2 表示待资源管理员协调。协调后 approve 重新检验资源，确认后才为 APPROVED。冲突解除不会触发后台自动批准。申请人可撤销后改选教室或时段；未取得确定结果的网络异常保持 PROCESSING 并重试。既有单级记录沿用原规则。

- `GET/POST /classroom-applications`（创建 `{classroomId,startTime,endTime,purpose}`）。
- `POST /classroom-applications/{id}/approve`、`/reject`、`/return` `{comment,revision}`；`/resubmit` `{purpose,revision}`；`/withdraw` 空对象。新两级申请必须带revision；旧单级记录兼容原comment请求。
- `GET /classroom-applications/policy` → `{steps,timeout,reviewSteps,legacyReview}`；`GET /classroom-applications/{id}/history` → 逐次事件，仅申请人或管理员可读。
- 申请：`{id,classroomId,classroomName,applicantId,applicantName,startTime,endTime,purpose,status,comment,pendingAction,lastError,currentStep,totalSteps,revision,approvalDeadline,applicantDepartment}`。状态 `PENDING,RETURNED,PROCESSING,APPROVED,REJECTED,WITHDRAWN,EXPIRED`，未确认远端前显示 PROCESSING；初审通过仍为PENDING并进入第2级。
- `GET/POST /repair-orders`（学生创建 `{classroomId,description,seatId?}`，seatId 必须属于该教室且已启用，否则 400。缺省或 null 沿用整室报修和原幂等指纹）。
- `POST /repair-orders/{id}/assign`：首次派单 `{technicianId}`，改派 `{technicianId,reason,expectedTechnicianId}`；`/start` 空对象，`/complete` `{note}`，`/accept` `{comment}`，`/return` `{comment}`（返修原因必填）。
- 工单：`{id,classroomId,classroomName,seatId,seatLabel,reporterId,reporterName,technicianId,technicianName,description,status,note,comment,pendingAction,lastError,createdAt,repairDeadline}`。旧工单截止时间可暂为空，由扫描器按原始上报时间补齐。状态 `REPORTED,ASSIGNED,PROCESSING,IN_PROGRESS,AWAITING_ACCEPTANCE,ACCEPTED`。
- 列表：管理员看全部，申请人仅自己，具有学生角色的上报人或具有维修角色的当前受派人可查看。维修人员只能处理分派自己的工单。
- `GET /audit-logs?page=1&pageSize=50` → 仅 `ADMIN` 可访问，按 ID 倒序分页返回流程应用（M2/M3）操作日志 `[{id,actorId,sourceType,sourceId,action,requestId,createdAt}]`；非管理员返回 403，越界分页返回 400。
- 两应用统一接受并回传 `[A-Za-z0-9._:-]{1,64}` 格式的 `X-Request-ID`；容器入口 Nginx 在上游已提供 `X-Request-Id` / `X-Forwarded-Proto` 时保持透传，缺失时回退为自身 `$request_id` 与 `$scheme`。

### M2 页面消费与错误反馈

policy 的 steps 表示新建流程配置，已有记录的节点以自身 totalSteps/currentStep 为准。reviewSteps 与 legacyReview 来自当前账号的服务端策略；两级初审还须按记录 applicantDepartment 核对院系。策略请求失败时页面关闭审核操作，不回退成“ADMIN均可审批”。所有判定仍由后端最终校验。

新两级记录示例：`{"id":101,"status":"PENDING","currentStep":2,"totalSteps":2,"revision":1,"approvalDeadline":"2026-10-28T09:00:00+08:00","applicantDepartment":"CS"}`；待协调期间尚未占用。策略示例：`{"steps":2,"timeout":"PT24H","reviewSteps":[2],"legacyReview":true}` 表示此账号只可操作两级流程的终审，旧单级记录另按legacyReview判断。

审核/退回/重提使用用户确认时的revision。409后刷新并重新确认，不自动换版本重放。错误例：`{"code":"STATE_CONFLICT","message":"申请已被更新，请刷新后重新操作","requestId":"m2-conflict-example"}`。页面展示响应的真实requestId；PROCESSING的排障编号从对应revision的审批历史取得，不以客户端随机值冒充。客户端时钟到期只关闭审核并提示等待服务端确认，不能自行把状态写成EXPIRED。

## M3 增量开发契约

M3-03 沿用既有状态机。返修原因须由服务端校验为1至1000字；改派只允许ASSIGNED，须提供原维修人员expectedTechnicianId、新technicianId及1至1000字reason。原首次派单请求保持兼容；过期负责人、非法状态返回409，权限不足403。`GET /repair-orders/{id}/history`仅管理员、报修人和当前维修人员可读，保留逐次原因、人员变化、操作者、时间和请求号。

M3-01 默认处理期限为PT24H、扫描间隔60000毫秒，可经M3_REPAIR_TIMEOUT、M3_REPAIR_SCAN_MS调整。上报时固定截止时间，修改配置仅影响新工单；旧工单缺少截止时间时按created_at与首次处理时配置补齐。REPORTED、ASSIGNED、IN_PROGRESS及PROCESSING/START适用，到达截止时间触发一次一级升级；待验收和已验收不升级。返修不重置期限。升级与管理员站内提醒是同一条持久化事件，具有工单/级别唯一约束；页面显示不代表邮件或微信送达。不复用资源限制outbox，不变更维修状态或资源版本。部署首次启用可能升级旧积压工单，应由管理员评估。

M3-02 `POST /repair-orders/{id}/review`接受`{rating,comment}`：rating为1至5整数，comment可空且最多1000字；仅具备学生角色的报修人对ACCEPTED工单评价，每单一次。相同幂等键和内容返回原结果；重复评价409、越权403、无效输入400。`GET /repair-orders/{id}/review`仅管理员或具备学生角色的报修人可读，未评价返回204。评价保留评价人和时间，不对外公开或改变维修状态。

`GET /repair-orders/escalations?page=1&pageSize=50`仅ADMIN可读，分页规则沿用现有列表，按升级时间、ID倒序返回`{id,repairId,level,observedStatus,deadline,escalatedAt,requestId,notificationStatus}`。AVAILABLE仅表示站内提醒已持久化、可供管理员查询，不表示外部通知送达。扫描采用ID分页并逐单事务处理，失败记录不会阻塞后续分页。

M3-04 验证上报至评价闭环、返修/改派、重复和并发、超时恢复，以及无其他占用干扰的多个维修来源。沿用现有HTTP和outbox契约；公共通知推送仍由公共层维护，站内事件不冒充外部送达。

## 内部接口

只在容器网络提供，均必须带 `X-Module-Key`。环境变量 `MODULE_KEY`，至少32字符；浏览器无法通过公共 Nginx 访问内部接口。

- `POST /internal/v1/identity` `{cookie,csrfToken,write}` → 用户。资源应用解析 JSESSIONID 并检查实际 Session；write=true 时核对该 Session 的 CSRF。流程应用每次将收到的 Cookie/CSRF 转交验证，不接受客户端自报身份。
- `GET /internal/v1/classrooms/{id}/repair-seats` → `[{id,label}]`，流程应用校验上报人的院系后使用，标签由资源应用提供。
- `GET /internal/v1/classrooms/{id}` → 教室；`GET /internal/v1/users` → 可用于分派的用户。流程应用校验院系/资格。
- 分派维修人员时使用 `/internal/v1/users?role=TECHNICIAN`，先按有效角色筛选，不因前200个学生账号占用名额而漏掉新维修人员。
- `PUT /internal/v1/restrictions/{sourceType}/{sourceId}`，请求 `{version,active,classroomId,startTime,endTime,actorId,requestId,systemRelease?,seatId?}`。seatId 只允许 M3 使用，未指定沿用整室限制及原命令指纹。指定后仅限制该座位的预约和签到，按座位判断维修免责。同一来源不可改变范围，整室申请审批仍需避开任一维修。先升级资源应用，再升级流程应用和前端。M2 使用申请区间，M3 建立时使用服务端当前时间且 endTime=null。`systemRelease` 默认为 `false`（缺省兼容历史调用方）；仅当 `sourceType=M2` 且 `active=false`（系统审批超时自动补偿）时允许传 `true`，用于其他来源或 `active=true` 返回 400。
- 返回 `{version,active,applied}`。相同版本同参数幂等；旧版本不执行并返回现有版本；相同版本不同内容409；解除保留版本墓碑。M2 创建检查个人预约、其他M2及M3；M3允许既有记录及多来源并存。来源归属教室不能变更。内部身份与命令响应携带请求标识。
- 已提交的命令可由持有模块密钥的流程服务重发确认。来源、版本、有效状态、教室、时间和操作者一致时，资源服务返回当前结果和 `applied=false`，即使原操作者后来被停用或失去角色也适用。确认不修改限制或追加审计。对于 `systemRelease=true` 的 M2 超时补偿解除，凭有效 `X-Module-Key` 与已存在的原始申请人 `actorId` 允许释放占用并记录系统审计（`actor_id=null`），即使该申请人此后已被停用或移除角色也不阻塞释放。其他新版本和不匹配的命令仍按当前权限校验。

跨应用操作先落库 outbox，网络在本地事务外，再提交最终状态。网络/5xx失败保留 pendingAction/lastError，按应用统一 `Clock` 执行指数退避重试（默认基础间隔 5 秒、上限 5 分钟，按 `due_at, id` 顺序扫描避免单条失败阻塞后续记录）。新两级M2的明确时段冲突转人工协调，版本不确定的409保持PROCESSING并重试，超过审批期限后转为系统补偿解除（`systemRelease=true`）；旧单级M2及M3的确定性资源冲突回到先前状态。解除使用递增版本，不允许旧建立请求重新生效；被超时或撤销替代的旧意图为SUPERSEDED。

M3增量验证（2026-11-03）：Java 21/PostgreSQL 18.6双后端91项、前端99项、真实HTTP/故障恢复/数据库隔离21项及Chromium主流程4项通过。覆盖旧库迁移、时间边界、并发防重、真实进程重启、失败回滚、跨页失败隔离、锁定工单跳过及查询权限。初始派单沿用旧请求指纹，兼容历史幂等结果。外部推送未接入；人工评审和远端CI尚未验证。
