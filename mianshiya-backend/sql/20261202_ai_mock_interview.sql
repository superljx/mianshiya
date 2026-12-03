-- AI 技术模拟面试：阶段一增量迁移
-- 配套设计：doc/ai-mock-interview-design.md 第6、16节。
-- 仅交付，未执行；先备份并确认目标库，在隔离测试库验证后发布。
-- MySQL 5.7+ / InnoDB / utf8mb4；不依赖CHECK、JSON类型、生成列或SKIP LOCKED。
-- 一次性版本迁移：不使用IF NOT EXISTS掩盖结构漂移。DDL隐式提交，不能整体事务回滚。
-- 不指定USE：由部署连接选定数据库；不修改旧题目生成表，不需重跑旧迁移。
-- 主键沿用既有迁移AUTO_INCREMENT；若应用统一分配ID，可显式插入，但必须统一分配策略。
-- 按本设计使用createdAt/updatedAt命名，实体需显式映射，不直接沿用createTime/updateTime。
-- 逻辑关联不设物理外键，应用负责归属、引用、清理和孤儿检查。
-- 状态/范围/JSON结构由应用校验；SHA-256统一使用小写十六进制。
-- 幂等键使用ascii_bin，应用限制可见ASCII且禁止首尾空格，避免尾空格比较语义歧义。
-- 金额均为估算/预留，非供应商账单；NULL代表未知。应用显式写入币种及预算上限。

CREATE TABLE ai_interview_session (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    userId BIGINT NOT NULL,
    createKey VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    inputHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    directionCode VARCHAR(64) NOT NULL,
    jobCode VARCHAR(64) NOT NULL,
    experienceType VARCHAR(16) NOT NULL COMMENT 'GRADUATE/YEARS',
    experienceYears INT NULL COMMENT 'GRADUATE为NULL；YEARS为1至30',
    difficulty VARCHAR(16) NOT NULL COMMENT 'EASY/MEDIUM/HARD',
    interviewerStyle VARCHAR(32) NOT NULL COMMENT 'FRIENDLY/PROFESSIONAL/STRICT',
    maxQuestions INT NOT NULL DEFAULT 10 COMMENT '应用限制1至20',
    configSnapshot MEDIUMTEXT NOT NULL COMMENT '规范化配置与策略JSON快照',
    systemPromptSnapshot MEDIUMTEXT NOT NULL COMMENT '内部模板，普通接口禁止返回',
    promptVersion VARCHAR(64) NOT NULL,
    promptHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/IN_PROGRESS/ENDING/ENDED',
    version BIGINT NOT NULL DEFAULT 0,
    nextSeq BIGINT NOT NULL DEFAULT 1 COMMENT '下一可分配消息序号；首条SYSTEM使用1',
    questionCount INT NOT NULL DEFAULT 0,
    followUpCount INT NOT NULL DEFAULT 0 COMMENT '累计追问数；单题追问数从消息另行校验',
    turnCount INT NOT NULL DEFAULT 0 COMMENT '已接受ANSWER数量，不含START',
    activeJobId BIGINT NULL COMMENT '当前对话或摘要作业',
    reportJobId BIGINT NULL,
    reportStatus VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUESTED'
        COMMENT 'NOT_REQUESTED/PENDING/GENERATING/READY/FAILED/NOT_APPLICABLE',
    lastCommittedSeq BIGINT NOT NULL DEFAULT 0,
    finalTranscriptSeq BIGINT NULL COMMENT '结束时冻结的有效消息边界',
    currentSummaryId BIGINT NULL,
    endRequestedAt DATETIME NULL,
    startedAt DATETIME NULL,
    endedAt DATETIME NULL,
    endReason VARCHAR(32) NULL COMMENT 'USER_END/AI_END/MAX_QUESTIONS/IDLE_TIMEOUT/DURATION_LIMIT/ADMIN_SAFETY',
    lastSeenAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lastActivityAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    presenceEpoch BIGINT NOT NULL DEFAULT 0,
    budgetLimit DECIMAL(18,6) NOT NULL COMMENT '必须显式给定；0禁止新增付费请求',
    reservedCost DECIMAL(18,6) NOT NULL DEFAULT 0,
    estimatedCost DECIMAL(18,6) NOT NULL DEFAULT 0 COMMENT '已知费用累计；未知部分见usageUnknown',
    currency VARCHAR(8) NOT NULL DEFAULT 'CNY',
    usageUnknown TINYINT NOT NULL DEFAULT 0,
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updatedAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deletedAt DATETIME NULL,
    isDelete TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_interview_session_create (userId, createKey),
    KEY idx_interview_session_user_time (userId, isDelete, createdAt, id),
    KEY idx_interview_session_seen (status, lastSeenAt),
    KEY idx_interview_session_activity (status, lastActivityAt),
    KEY idx_interview_session_started (status, startedAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI模拟面试房间';

CREATE TABLE ai_interview_message (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    userId BIGINT NOT NULL COMMENT '房间所有者，须与session一致',
    seq BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL COMMENT 'SYSTEM/USER/ASSISTANT；仅服务端分配',
    messageType VARCHAR(24) NOT NULL COMMENT 'SYSTEM_SNAPSHOT/START/ANSWER/QUESTION/FOLLOW_UP/CLARIFY/CLOSING',
    content MEDIUMTEXT NOT NULL,
    contentHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contentStatus VARCHAR(24) NOT NULL DEFAULT 'COMMITTED' COMMENT 'COMMITTED/REJECTED/REDACTED',
    jobId BIGINT NULL COMMENT '仅作业产出的消息设置；输入USER消息保持NULL',
    replyToMessageId BIGINT NULL,
    questionNo INT NULL,
    provider VARCHAR(64) NULL,
    model VARCHAR(128) NULL,
    promptVersion VARCHAR(64) NULL,
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_message_seq (sessionId, seq),
    UNIQUE KEY uk_interview_message_job_role (jobId, role),
    KEY idx_interview_message_session_job (sessionId, jobId, role)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试对话事实';

CREATE TABLE ai_interview_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    userId BIGINT NOT NULL,
    clientEventId VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    eventType VARCHAR(32) NOT NULL COMMENT 'START/MESSAGE/END/RETRY；服务端事件使用保留键命名空间',
    inputHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '含sessionId、事件类型和规范化载荷',
    payload MEDIUMTEXT NOT NULL COMMENT 'JSON引用消息ID等，不重复保存完整回答正文',
    status VARCHAR(32) NOT NULL DEFAULT 'ACCEPTED' COMMENT 'ACCEPTED/SUCCEEDED/FAILED/CANCELED',
    responseSnapshot MEDIUMTEXT NULL COMMENT '稳定受理响应JSON；异步结果通过job查询',
    jobId BIGINT NULL COMMENT '首个关联作业；其他派生作业通过eventId查询',
    resultVersion BIGINT NULL COMMENT '受理后房间版本',
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_event_client (userId, clientEventId),
    KEY idx_interview_event_session_time (sessionId, createdAt, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试幂等命令与领域事件';

CREATE TABLE ai_interview_job (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    eventId BIGINT NOT NULL COMMENT '系统触发同样先持久化幂等事件',
    jobType VARCHAR(24) NOT NULL COMMENT 'START/TURN/SUMMARY/REPORT',
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/RETRY_WAIT/SUCCEEDED/FAILED/UNKNOWN/CANCELED',
    attemptCount INT NOT NULL DEFAULT 0 COMMENT '人工重试不得清零',
    maxAttempts INT NOT NULL DEFAULT 2 COMMENT '总尝试次数上限，不是额外重试次数',
    nextRunAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    leaseOwner VARCHAR(128) NULL,
    leaseUntil DATETIME NULL,
    heartbeatAt DATETIME NULL,
    fenceVersion BIGINT NOT NULL DEFAULT 0,
    expectedSessionVersion BIGINT NOT NULL,
    contextEndSeq BIGINT NOT NULL COMMENT '冻结的输入消息边界',
    contextHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '冻结输入后、发请求前必须赋值',
    promptVersion VARCHAR(64) NOT NULL,
    routeSnapshot MEDIUMTEXT NOT NULL COMMENT '路由、模型、参数及价格版本JSON；不得存密钥',
    inputSnapshot MEDIUMTEXT NOT NULL COMMENT '不可变输入或可重建的消息/摘要引用清单JSON',
    outputContent MEDIUMTEXT NULL COMMENT '校验后的暂存输出；过期fence不得覆盖',
    outputHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    outputState VARCHAR(24) NOT NULL DEFAULT 'NONE' COMMENT 'NONE/SAVED/APPLIED；取消的暂存输出不得应用',
    finishReason VARCHAR(64) NULL,
    providerRequestId VARCHAR(256) NULL,
    errorCode VARCHAR(64) NULL,
    errorMessage VARCHAR(1024) NULL COMMENT '仅脱敏错误摘要',
    startedAt DATETIME NULL,
    finishedAt DATETIME NULL,
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updatedAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_job_event_type (eventId, jobType),
    KEY idx_interview_job_schedule (status, nextRunAt, id),
    KEY idx_interview_job_lease (status, leaseUntil),
    KEY idx_interview_job_session_time (sessionId, createdAt, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试持久化作业';

CREATE TABLE ai_interview_summary (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    summaryVersion BIGINT NOT NULL,
    coveredThroughSeq BIGINT NOT NULL,
    previousSummaryId BIGINT NULL,
    content MEDIUMTEXT NOT NULL,
    contentHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    promptVersion VARCHAR(64) NOT NULL,
    sourceTranscriptHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tokenEstimate BIGINT NOT NULL COMMENT '保守估算，不是供应商实际usage',
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_summary_version (sessionId, summaryVersion)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试上下文摘要快照';

CREATE TABLE ai_interview_report (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    reportVersion BIGINT NOT NULL,
    jobId BIGINT NOT NULL COMMENT '确定性样本不足报告也可通过无付费REPORT作业产出',
    status VARCHAR(24) NOT NULL DEFAULT 'READY' COMMENT '仅验证完成的正式版本写READY；失败记作业与房间',
    transcriptEndSeq BIGINT NOT NULL,
    transcriptHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    promptVersion VARCHAR(64) NOT NULL,
    provider VARCHAR(64) NULL COMMENT '确定性报告为NULL',
    model VARCHAR(128) NULL,
    schemaVersion VARCHAR(32) NOT NULL DEFAULT 'v1',
    overallScore DECIMAL(5,2) NULL COMMENT '服务端计算0至100；样本不足为NULL',
    confidence VARCHAR(16) NOT NULL COMMENT 'LOW/MEDIUM/HIGH',
    sampleSufficient TINYINT NOT NULL DEFAULT 0,
    summary MEDIUMTEXT NOT NULL COMMENT '面试总评',
    scoreDetails MEDIUMTEXT NOT NULL COMMENT '维度分数、权重和说明JSON',
    strengths MEDIUMTEXT NOT NULL COMMENT 'JSON数组',
    weaknesses MEDIUMTEXT NOT NULL COMMENT 'JSON数组',
    evidence MEDIUMTEXT NOT NULL COMMENT '已验证的本房间冻结记录证据JSON数组',
    improvementPlan MEDIUMTEXT NOT NULL COMMENT 'JSON数组',
    markdown MEDIUMTEXT NULL COMMENT '服务端由已验证结构生成；展示仍须安全渲染',
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_report_version (sessionId, reportVersion),
    UNIQUE KEY uk_interview_report_job (jobId)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试复盘版本';

CREATE TABLE ai_interview_call_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sessionId BIGINT NOT NULL,
    jobId BIGINT NOT NULL,
    attemptNo INT NOT NULL,
    callPurpose VARCHAR(32) NOT NULL COMMENT 'START/TURN/SUMMARY/REPORT/FORMAT_REPAIR；主备分别记真实调用',
    traceId VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '每次真实供应商请求独立，不复用HTTP链路ID',
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(128) NOT NULL,
    providerRequestId VARCHAR(256) NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'STARTED' COMMENT 'STARTED/SUCCESS/FAILED/UNKNOWN',
    stage VARCHAR(32) NOT NULL DEFAULT 'STARTED' COMMENT 'STARTED/REQUEST_SENT/RESPONSE_RECEIVED/OUTPUT_SAVED/RESULT_COMMITTED',
    fenceVersion BIGINT NOT NULL COMMENT '本次调用领取作业时的fence',
    inputTokens BIGINT NULL,
    outputTokens BIGINT NULL,
    cacheHit TINYINT NULL COMMENT 'NULL未知、0未命中、1命中',
    latencyMs BIGINT NULL,
    reservedCost DECIMAL(18,6) NOT NULL DEFAULT 0 COMMENT '本次调用预算预留；未知费用不得自动释放',
    estimatedCost DECIMAL(18,6) NULL,
    currency VARCHAR(8) NOT NULL DEFAULT 'CNY',
    pricingVersion VARCHAR(64) NOT NULL,
    promptVersion VARCHAR(64) NOT NULL,
    contextHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    errorCode VARCHAR(64) NULL,
    errorMessage VARCHAR(1024) NULL COMMENT '禁止存放原文、凭据或完整供应商响应',
    createdAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updatedAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_call_trace (traceId),
    KEY idx_interview_call_session_time (sessionId, createdAt),
    KEY idx_interview_call_provider_time (provider, model, createdAt),
    KEY idx_interview_call_job (jobId, attemptNo),
    KEY idx_interview_call_reconcile (status, createdAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI面试逐次调用审计';

-- 实施约束：
-- 1. 创建事务插入session与SYSTEM(seq=1)后，同事务设置nextSeq=2、lastCommittedSeq=1。
-- 2. START/MESSAGE/END及作业提交先按id+userId锁房间，再锁作业；网络调用必须在事务外。
-- 3. 单房间有效作业依赖房间行锁+activeJobId，不能只依赖job表索引或Redis锁。
-- 4. 每用户最多1个进行中房间：所有START路径先锁同一用户行，再锁房间并检查；
--    不同房间各自加锁不能实现用户级互斥。用户级串行锁须纳入统一锁顺序。
-- 5. 摘要作为同一事件的SUMMARY作业，UNIQUE(eventId,jobType)允许同时存在TURN/REPORT；
--    应用先完成摘要再执行依赖作业。多段报告一期在同一REPORT作业内编排，每次调用独立审计。
-- 6. 人工恢复复用原作业与已保存输出；确需新作业时新建幂等RETRY事件，不突破原逻辑总尝试预算。
-- 7. SYSTEM消息不返回前端；只有COMMITTED且获准展示的USER/ASSISTANT进入普通消息接口。
-- 8. 会话逻辑删除不释放createKey；清除session前必须先实现独立幂等墓碑或满足保留期。
-- 9. 全局/用户日预算需对接共享预算账本，以上房间字段与调用日志不是完整共享预算引擎；
--    在账本未完成前保持付费开关关闭，不能靠SUM日志无锁判定剩余额度。
-- 10. 一期MySQL轮询不依赖Outbox，本迁移不创建可选Outbox；确需外部投递时单独迁移。
-- 11. 不附带DROP回滚：停Worker/关闭入口后核对数据，新增表可保留以安全回退应用。

-- 以下只读检查可在迁移后执行：预期返回7行，并逐表SHOW CREATE TABLE核对约束。
SELECT TABLE_NAME, ENGINE, TABLE_COLLATION
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN (
    'ai_interview_session', 'ai_interview_message', 'ai_interview_event',
    'ai_interview_job', 'ai_interview_summary', 'ai_interview_report',
    'ai_interview_call_log'
  )
ORDER BY TABLE_NAME;
