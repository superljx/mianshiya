-- 用途：AI题目/题解生成的持久化任务、调用审计、候选题解、审核和可靠事件。
-- 配套文档：doc/ai-generation-implementation-plan.md
-- 仅交付迁移脚本，未执行。先备份、确认数据库、检查实际表结构，在测试库验证后发布。
-- 基于现有database.sql：question_bank_question已有(questionBankId,questionId)唯一约束且硬删除，不重复添加。
-- 不包含user资料字段变更，该变更已存在于database.sql。
-- 使用InnoDB/utf8mb4，兼容MySQL 5.7+；不依赖JSON/CHECK/生成列/SKIP LOCKED。
-- 本文件是一次性版本迁移，不可整文件重复执行。DDL存在隐式提交，不能靠事务整体回滚。
-- 迁移工具应记录版本；执行前核对SHOW CREATE TABLE及information_schema，部分成功后按实际状态恢复。
-- 逻辑关联不设物理外键，沿用项目风格：应用负责存在性检查、删除策略、审计和孤儿数据巡检。

CREATE TABLE ai_generation_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    taskType VARCHAR(32) NOT NULL COMMENT 'QUESTIONS/ANSWERS/QUESTIONS_WITH_ANSWERS',
    adminId BIGINT NOT NULL COMMENT '实际提交管理员',
    questionBankId BIGINT NULL COMMENT '生成题目必须指定有效题库',
    parentTaskId BIGINT NULL COMMENT '可选父任务',
    directionCode VARCHAR(64) NULL COMMENT '方向字典编码',
    inputSnapshot MEDIUMTEXT NOT NULL COMMENT '脱敏输入JSON；限制长度并受控访问',
    inputHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范化请求SHA-256',
    idempotencyKey VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    promptVersion VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    targetCount INT NOT NULL COMMENT '目标题数；组合任务另以items统计题解阶段',
    succeededCount INT NOT NULL DEFAULT 0,
    failedCount INT NOT NULL DEFAULT 0,
    reservedCost DECIMAL(18,6) NOT NULL DEFAULT 0 COMMENT '预算预留，非实际账单',
    estimatedCost DECIMAL(18,6) NOT NULL DEFAULT 0 COMMENT '累计估算费用',
    currency VARCHAR(8) NOT NULL DEFAULT 'CNY',
    cancelRequested TINYINT NOT NULL DEFAULT 0,
    leaseOwner VARCHAR(128) NULL,
    leaseUntil DATETIME NULL,
    heartbeatAt DATETIME NULL,
    nextRunAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    attemptCount INT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁/租约fencing token',
    errorCode VARCHAR(64) NULL,
    errorMessage VARCHAR(1024) NULL COMMENT '脱敏错误摘要',
    startedAt DATETIME NULL,
    finishedAt DATETIME NULL,
    createTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updateTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ai_task_idempotency (adminId, idempotencyKey),
    KEY idx_ai_task_schedule (status, nextRunAt, id),
    KEY idx_ai_task_lease (status, leaseUntil),
    KEY idx_ai_task_admin_time (adminId, createTime),
    KEY idx_ai_task_parent (parentTaskId)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI生成任务';

CREATE TABLE ai_generation_item (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    taskId BIGINT NOT NULL,
    itemType VARCHAR(16) NOT NULL COMMENT 'QUESTION/ANSWER',
    sequenceNo INT NOT NULL COMMENT '同任务同类型序号从1开始',
    dependsOnItemId BIGINT NULL COMMENT '题解依赖的生成题目项',
    questionId BIGINT NULL,
    questionVersion BIGINT NULL COMMENT '生成时的题目内容版本',
    inputSnapshot MEDIUMTEXT NULL COMMENT '题目和说明快照，受控留存',
    inputHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    outputContent MEDIUMTEXT NULL COMMENT '待落库输出，用于故障恢复；受控留存',
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    attemptCount INT NOT NULL DEFAULT 0,
    leaseOwner VARCHAR(128) NULL,
    leaseUntil DATETIME NULL,
    heartbeatAt DATETIME NULL,
    nextRunAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 COMMENT '租约fencing token',
    errorCode VARCHAR(64) NULL,
    errorMessage VARCHAR(1024) NULL,
    createTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updateTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ai_item_sequence (taskId, itemType, sequenceNo),
    KEY idx_ai_item_schedule (status, nextRunAt, id),
    KEY idx_ai_item_lease (status, leaseUntil),
    KEY idx_ai_item_question (questionId),
    KEY idx_ai_item_dependency (dependsOnItemId)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI逐题逐阶段执行项';

CREATE TABLE ai_call_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    taskId BIGINT NOT NULL,
    itemId BIGINT NULL COMMENT '批量题目调用可关联任务而非单项',
    traceId VARCHAR(64) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(128) NOT NULL,
    providerRequestId VARCHAR(256) NULL,
    promptVersion VARCHAR(64) NOT NULL,
    promptHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attemptNo INT NOT NULL,
    status VARCHAR(32) NOT NULL COMMENT 'SUCCESS/FAILED/TIMEOUT/REJECTED',
    latencyMs BIGINT NOT NULL DEFAULT 0,
    inputTokens BIGINT NULL COMMENT '未知不能当作0',
    outputTokens BIGINT NULL,
    cacheHit TINYINT NOT NULL DEFAULT 0,
    estimatedCost DECIMAL(18,6) NULL COMMENT '未知允许null',
    currency VARCHAR(8) NOT NULL DEFAULT 'CNY',
    pricingVersion VARCHAR(64) NULL COMMENT '费用估算使用的价格版本',
    errorCode VARCHAR(64) NULL,
    errorMessage VARCHAR(1024) NULL,
    createTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_ai_call_task (taskId, createTime),
    KEY idx_ai_call_item (itemId),
    KEY idx_ai_call_model_time (provider, model, createTime),
    KEY idx_ai_call_status_time (status, createTime),
    KEY idx_ai_call_trace (traceId)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI每次调用脱敏审计';

ALTER TABLE question
    ADD COLUMN sourceType VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL/AI',
    ADD COLUMN generationItemId BIGINT NULL COMMENT '生成来源项；手工题目为null',
    ADD COLUMN reviewStatus VARCHAR(16) NOT NULL DEFAULT 'APPROVED' COMMENT 'PENDING/APPROVED/REJECTED；历史题目保持可见',
    ADD COLUMN contentVersion BIGINT NOT NULL DEFAULT 1 COMMENT '标题/正文/方向标签变化时递增',
    ADD COLUMN contentFingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '规范化题目SHA-256，非全局唯一',
    ADD COLUMN reviewedBy BIGINT NULL,
    ADD COLUMN reviewedAt DATETIME NULL,
    ADD COLUMN reviewComment VARCHAR(1024) NULL,
    ADD UNIQUE KEY uk_question_generation_item (generationItemId),
    ADD KEY idx_question_review_time (reviewStatus, createTime, id),
    ADD KEY idx_question_fingerprint (contentFingerprint);
-- AI新增题目必须显式写PENDING，不能依赖APPROVED默认值；默认值仅用于兼容历史数据/旧手工入口。
-- 指纹不是全局唯一：跨题库和业务范围由应用确定，不把正常同名题目变成数据库错误。

CREATE TABLE question_answer_version (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    questionId BIGINT NOT NULL,
    versionNo BIGINT NOT NULL COMMENT '锁定题目行后分配，不能无锁max+1',
    questionVersion BIGINT NOT NULL COMMENT '生成基于的题目版本',
    generationItemId BIGINT NULL COMMENT 'AI项防重复写入',
    sourceType VARCHAR(16) NOT NULL DEFAULT 'AI',
    markdown MEDIUMTEXT NOT NULL,
    reviewStatus VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    createdBy BIGINT NOT NULL,
    reviewedBy BIGINT NULL,
    reviewedAt DATETIME NULL,
    reviewComment VARCHAR(1024) NULL,
    createTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updateTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_answer_version (questionId, versionNo),
    UNIQUE KEY uk_answer_generation_item (generationItemId),
    KEY idx_answer_review_time (reviewStatus, createTime),
    KEY idx_answer_question_time (questionId, createTime)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='候选与历史题解，审核后发布至question.answer';

CREATE TABLE ai_outbox_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    eventKey VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    eventType VARCHAR(64) NOT NULL,
    aggregateType VARCHAR(32) NOT NULL,
    aggregateId BIGINT NOT NULL,
    aggregateVersion BIGINT NOT NULL COMMENT '消费者按版本抵御乱序',
    payload MEDIUMTEXT NOT NULL COMMENT '最小必要事件JSON，禁止密钥及敏感资料',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attemptCount INT NOT NULL DEFAULT 0,
    nextRunAt DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    leaseOwner VARCHAR(128) NULL,
    leaseUntil DATETIME NULL,
    version BIGINT NOT NULL DEFAULT 0,
    errorMessage VARCHAR(1024) NULL,
    publishedAt DATETIME NULL,
    createTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updateTime DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ai_event_key (eventKey),
    KEY idx_ai_event_schedule (status, nextRunAt, id),
    KEY idx_ai_event_aggregate (aggregateType, aggregateId, aggregateVersion),
    KEY idx_ai_event_lease (status, leaseUntil)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='事务后可靠事件，初期直接驱动ES同步';

-- 发布前检查（只读）：核对现有硬删除关联表是否存在异常重复，不自动删除任何业务数据。
SELECT questionBankId, questionId, COUNT(*) AS duplicateCount
FROM question_bank_question
GROUP BY questionBankId, questionId HAVING COUNT(*) > 1;
-- 方向字典、Prompt模板、SDK配置初期采用版本化应用配置，不额外建表。
-- 配额初期使用Redis原子预留+数据库调用审计对账；不在本文件写入任何Redis清理操作。
-- 回退：优先关闭AI入口/Worker并保留任务、候选及日志，不执行破坏性DROP；应用恢复到支持审核隔离的版本。
