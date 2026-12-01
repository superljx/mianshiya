package com.ljx.mianshiya.ai.store;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.ljx.mianshiya.config.AiConfig;
import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;

@Service
public class AiTaskStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    @org.springframework.beans.factory.annotation.Autowired
    private AiConfig config = new AiConfig();
    private int attempts() { return Math.max(1, Math.min(10, config.getMaxAttempts())); }

    public AiTaskStore(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public Map<String, Object> task(long id) {
        Map<String, Object> task = one("SELECT * FROM ai_generation_task WHERE id=?", id);
        if (task == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "任务不存在");
        task.put("stageCounts", jdbc.queryForList("SELECT itemType,status,COUNT(*) AS count FROM ai_generation_item WHERE taskId=? GROUP BY itemType,status", id));
        return task;
    }
    public Map<String, Object> item(long id) { return one("SELECT * FROM ai_generation_item WHERE id=?", id); }
    public Map<String, Object> questionSnapshot(long id) {
        return one("SELECT * FROM question WHERE id=? AND isDelete=0", id);
    }

    public long createTask(long adminId, String idem, String inputHash, String type, Long bankId,
                           String direction, String snapshot, int target, String promptVersion,
                           BigDecimal reservedCost, List<Map<String, Object>> items) {
        try {
            return tx.execute(s -> {
                Map<String, Object> existing = one("SELECT * FROM ai_generation_task WHERE adminId=? AND idempotencyKey=?", adminId, idem);
                if (existing != null) return sameRequest(existing, inputHash);
                assertActive(adminId, bankId, false);
                long id = insert("INSERT INTO ai_generation_task(adminId,idempotencyKey,inputHash,taskType,questionBankId,directionCode,inputSnapshot,targetCount,promptVersion,reservedCost) VALUES(?,?,?,?,?,?,?,?,?,?)",
                        adminId, idem, inputHash, type, bankId, direction, snapshot, target, promptVersion, reservedCost.multiply(BigDecimal.valueOf((long) attempts() * (config.isFallbackEnabled() ? 2 : 1))));
                Map<Integer, Long> dependencies = new HashMap<>();
                for (Map<String, Object> v : items) {
                    if (!"QUESTION".equals(v.get("itemType"))) continue;
                    long itemId = insertItem(id, v, null);
                    dependencies.put(((Number) v.get("sequenceNo")).intValue(), itemId);
                }
                for (Map<String, Object> v : items) {
                    if (!"ANSWER".equals(v.get("itemType"))) continue;
                    Object seq = v.getOrDefault("dependsOnSequenceNo", v.get("sequenceNo"));
                    Long dependency = v.get("questionId") == null ? dependencies.get(((Number) seq).intValue()) : null;
                    if (v.get("questionId") == null && dependency == null) throw new IllegalArgumentException("题解缺少依赖题目");
                    insertItem(id, v, dependency);
                }
                return id;
            });
        } catch (DuplicateKeyException e) {
            Map<String, Object> existing = one("SELECT * FROM ai_generation_task WHERE adminId=? AND idempotencyKey=?", adminId, idem);
            if (existing == null) throw e;
            return sameRequest(existing, inputHash);
        }
    }

    private long sameRequest(Map<String, Object> existing, String hash) {
        if (!Objects.equals(hash, existing.get("inputHash"))) throw new BusinessException(ErrorCode.OPERATION_ERROR, "幂等键已用于不同请求");
        return number(existing, "id");
    }

    private long insertItem(long taskId, Map<String, Object> v, Long dependency) {
        Object snapshot = v.get("inputSnapshot");
        return insert("INSERT INTO ai_generation_item(taskId,itemType,sequenceNo,dependsOnItemId,questionId,questionVersion,inputSnapshot,inputHash) VALUES(?,?,?,?,?,?,?,?)",
                taskId, v.get("itemType"), v.get("sequenceNo"), dependency, v.get("questionId"), v.get("questionVersion"),
                snapshot == null || snapshot instanceof String ? snapshot : JSONUtil.toJsonStr(snapshot), v.get("inputHash"));
    }

    public Map<String, Object> pageTasks(long current, long size, String status, String type) {
        String where = " WHERE 1=1";
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isEmpty()) { where += " AND status=?"; args.add(status); }
        if (type != null && !type.isEmpty()) { where += " AND taskType=?"; args.add(type); }
        Map<String, Object> result = page("ai_generation_task", where, args, current, size);
        @SuppressWarnings("unchecked") List<Map<String, Object>> records = (List<Map<String, Object>>) result.get("records");
        for (Map<String, Object> record : records) record.put("stageCounts", jdbc.queryForList("SELECT itemType,status,COUNT(*) AS count FROM ai_generation_item WHERE taskId=? GROUP BY itemType,status", record.get("id")));
        return result;
    }

    public Map<String, Object> pageItems(long taskId, long current, long size) {
        Map<String, Object> page = page("ai_generation_item", " WHERE taskId=?", Collections.singletonList(taskId), current, size);
        @SuppressWarnings("unchecked") List<Map<String, Object>> records = (List<Map<String, Object>>) page.get("records");
        for (Map<String, Object> record : records) {
            Map<String, Object> answer = one("SELECT id FROM question_answer_version WHERE generationItemId=?", record.get("id"));
            if (answer != null) record.put("answerVersionId", answer.get("id"));
        }
        return page;
    }

    private Map<String, Object> page(String table, String where, List<?> parameters, long current, long size) {
        current = Math.max(1, current); size = Math.min(100, Math.max(1, size));
        List<Object> args = new ArrayList<>(parameters);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + where, Long.class, args.toArray());
        args.add(size); args.add((current - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM " + table + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("records", rows); page.put("total", total); page.put("current", current); page.put("size", size);
        return page;
    }

    public void cancel(long id) {
        tx.execute(s -> {
            if (lockTask(id) == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "任务不存在");
            jdbc.update("UPDATE ai_generation_task SET cancelRequested=1 WHERE id=? AND status IN ('QUEUED','RUNNING')", id);
            jdbc.update("UPDATE ai_generation_item SET status='CANCELED',version=version+1,leaseUntil=NULL WHERE taskId=? AND status IN ('QUEUED','RUNNING')", id);
            refresh(id);
            return null;
        });
    }

    public void retry(long id) {
        tx.execute(s -> {
            Map<String, Object> task = lockTask(id);
            if (task == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "任务不存在");
            if (number(task, "cancelRequested") != 0) throw new BusinessException(ErrorCode.OPERATION_ERROR, "已取消任务不可重试，请创建新任务");
            assertActive(number(task, "adminId"), nullableNumber(task.get("questionBankId")), true);
            // 总调用次数不因人工重试清零，防止重复点击绕过预算边界。
            int changed = jdbc.update("UPDATE ai_generation_item SET status='QUEUED',errorCode=NULL,errorMessage=NULL,nextRunAt=NOW(),version=version+1 WHERE taskId=? AND status IN ('FAILED','DEPENDENCY_FAILED') AND (attemptCount<? OR outputContent IS NOT NULL)", id, attempts());
            if (changed == 0) throw new BusinessException(ErrorCode.OPERATION_ERROR, "没有可重试执行项，次数耗尽请新建任务");
            jdbc.update("UPDATE ai_generation_task SET status='QUEUED',finishedAt=NULL WHERE id=? AND EXISTS(SELECT 1 FROM ai_generation_item WHERE taskId=? AND status='QUEUED')", id, id);
            refresh(id);
            return null;
        });
    }

    public Map<String, Object> claim(String owner, int leaseSeconds) {
        List<Map<String, Object>> candidates = jdbc.queryForList("SELECT i.id,i.taskId FROM ai_generation_item i JOIN ai_generation_task t ON t.id=i.taskId LEFT JOIN ai_generation_item p ON p.id=i.dependsOnItemId WHERE t.cancelRequested=0 AND t.status IN ('QUEUED','RUNNING') AND ((i.status='QUEUED' AND i.nextRunAt<=NOW()) OR (i.status='RUNNING' AND i.leaseUntil<NOW())) AND (i.dependsOnItemId IS NULL OR p.status='SUCCEEDED') ORDER BY i.id LIMIT 20");
        for (Map<String, Object> candidate : candidates) {
            Map<String, Object> claimed = tx.execute(s -> {
                long taskId = number(candidate, "taskId");
                Map<String, Object> task = lockTask(taskId);
                if (number(task, "cancelRequested") != 0 || !("QUEUED".equals(task.get("status")) || "RUNNING".equals(task.get("status")))) return null;
                try { assertActive(number(task, "adminId"), nullableNumber(task.get("questionBankId")), true); }
                catch (IllegalStateException e) {
                    jdbc.update("UPDATE ai_generation_item SET status='FAILED',errorCode='RESOURCE_INVALID',errorMessage='管理员或题库已失效',version=version+1 WHERE taskId=? AND status IN ('QUEUED','RUNNING')", taskId);
                    refresh(taskId); return null;
                }
                long itemId = number(candidate, "id");
                int n = jdbc.update("UPDATE ai_generation_item SET status='RUNNING',leaseOwner=?,leaseUntil=DATE_ADD(NOW(),INTERVAL ? SECOND),heartbeatAt=NOW(),version=version+1,attemptCount=attemptCount+1 WHERE id=? AND (attemptCount<? OR outputContent IS NOT NULL) AND ((status='QUEUED' AND nextRunAt<=NOW()) OR (status='RUNNING' AND leaseUntil<NOW()))", owner, leaseSeconds, itemId, attempts());
                if (n == 0) {
                    jdbc.update("UPDATE ai_generation_item SET status='FAILED',errorCode='ATTEMPTS_EXHAUSTED',leaseUntil=NULL WHERE id=? AND attemptCount>=? AND outputContent IS NULL AND (status='QUEUED' OR (status='RUNNING' AND leaseUntil<NOW()))", itemId, attempts());
                    refresh(taskId); return null;
                }
                jdbc.update("UPDATE ai_generation_task SET status='RUNNING',startedAt=COALESCE(startedAt,NOW()) WHERE id=?", taskId);
                Map<String, Object> result = item(itemId);
                result.put("task", task);
                return result;
            });
            if (claimed != null) return claimed;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> claimBatch(String owner, int leaseSeconds, int batchSize) {
        Map<String, Object> first = claim(owner, leaseSeconds);
        if (first == null) return Collections.emptyList();
        List<Map<String, Object>> batch = new ArrayList<>(); batch.add(first);
        if (!"QUESTION".equals(first.get("itemType")) || first.get("outputContent") != null) return batch;
        long taskId = number(first, "taskId");
        tx.execute(s -> {
            Map<String, Object> task = lockTask(taskId);
            if (number(task, "cancelRequested") != 0 || !"RUNNING".equals(task.get("status"))) return null;
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id FROM ai_generation_item WHERE taskId=? AND itemType='QUESTION' AND outputContent IS NULL AND attemptCount<? AND ((status='QUEUED' AND nextRunAt<=NOW()) OR (status='RUNNING' AND leaseUntil<NOW())) ORDER BY id LIMIT ?", taskId, attempts(), Math.max(0, Math.min(10, batchSize) - 1));
            for (Map<String, Object> row : rows) {
                long id = number(row, "id");
                int changed = jdbc.update("UPDATE ai_generation_item SET status='RUNNING',leaseOwner=?,leaseUntil=DATE_ADD(NOW(),INTERVAL ? SECOND),heartbeatAt=NOW(),version=version+1,attemptCount=attemptCount+1 WHERE id=? AND attemptCount<? AND ((status='QUEUED' AND nextRunAt<=NOW()) OR (status='RUNNING' AND leaseUntil<NOW()))", owner, leaseSeconds, id, attempts());
                if (changed == 1) { Map<String, Object> claimed = item(id); claimed.put("task", task); batch.add(claimed); }
            }
            return null;
        });
        return batch;
    }

    public void saveBatchOutput(List<Map<String, Object>> items, List<String> outputs, String owner) {
        if (items.size() != outputs.size()) throw new IllegalArgumentException("输出数量不匹配");
        tx.execute(s -> {
            Map<String, Object> task = lockTask(number(items.get(0), "taskId"));
            if (number(task, "cancelRequested") != 0 || !"RUNNING".equals(task.get("status"))) throw new IllegalStateException("任务不可执行");
            for (int i=0;i<items.size();i++) saveOutput(number(items.get(i), "id"), number(items.get(i), "version"), owner, outputs.get(i));
            return null;
        });
    }

    public boolean heartbeat(long id, long version, String owner, int seconds) {
        return jdbc.update("UPDATE ai_generation_item i JOIN ai_generation_task t ON t.id=i.taskId SET i.leaseUntil=DATE_ADD(NOW(),INTERVAL ? SECOND),i.heartbeatAt=NOW() WHERE i.id=? AND i.version=? AND i.leaseOwner=? AND i.status='RUNNING' AND i.leaseUntil>NOW() AND t.cancelRequested=0", seconds, id, version, owner) == 1;
    }

    public void authorizeCall(long id, long version, String owner, int seconds) {
        Map<String, Object> initial = item(id);
        tx.execute(s -> {
            Map<String, Object> task = lockTask(number(initial, "taskId"));
            assertActive(number(task, "adminId"), nullableNumber(task.get("questionBankId")), true);
            if (!heartbeat(id, version, owner, seconds)) throw new IllegalStateException("执行租约已失效");
            return null;
        });
    }

    public void saveOutput(long id, long version, String owner, String output) {
        int n = jdbc.update("UPDATE ai_generation_item i JOIN ai_generation_task t ON t.id=i.taskId SET i.outputContent=? WHERE i.id=? AND i.version=? AND i.leaseOwner=? AND i.status='RUNNING' AND i.leaseUntil>NOW() AND t.cancelRequested=0", output, id, version, owner);
        if (n != 1) throw new IllegalStateException("执行租约已失效");
    }

    public void persistResult(long id, long version, String owner, String tags) {
        Map<String, Object> initial = item(id);
        tx.execute(s -> {
            long taskId = number(initial, "taskId");
            Map<String, Object> task = lockTask(taskId);
            // 使用数据库时钟校验租约，避免DATETIME在不同驱动下返回LocalDateTime/Timestamp的差异，
            // 同时避免应用与数据库时钟偏差导致误判。任务锁仍先于执行项锁。
            Map<String, Object> item = one("SELECT * FROM ai_generation_item WHERE id=? AND version=? AND leaseOwner=? AND status='RUNNING' AND leaseUntil>NOW() FOR UPDATE", id, version, owner);
            if (item == null || number(task,"cancelRequested") != 0) throw new IllegalStateException("执行租约已失效");
            assertActive(number(task, "adminId"), nullableNumber(task.get("questionBankId")), true);
            String output = (String) item.get("outputContent");
            if (output == null || output.isEmpty()) throw new IllegalStateException("没有可恢复输出");
            long questionId;
            if ("QUESTION".equals(item.get("itemType"))) {
                String fingerprint = DigestUtil.sha256Hex(output);
                Long duplicates = jdbc.queryForObject("SELECT COUNT(*) FROM question q JOIN question_bank_question b ON b.questionId=q.id WHERE b.questionBankId=? AND q.isDelete=0 AND (q.contentFingerprint=? OR q.title=?)", Long.class, task.get("questionBankId"), fingerprint, output);
                if (duplicates != null && duplicates > 0) throw new com.ljx.mianshiya.ai.core.AiCallException("DUPLICATE_QUESTION", true, null);
                questionId = insert("INSERT INTO question(title,content,tags,userId,sourceType,generationItemId,reviewStatus,contentVersion,contentFingerprint) VALUES(?,?,?,?, 'AI',?,'PENDING',1,?)", output, output, tags, task.get("adminId"), id, fingerprint);
                jdbc.update("INSERT INTO question_bank_question(questionBankId,questionId,userId) VALUES(?,?,?)", task.get("questionBankId"), questionId, task.get("adminId"));
                jdbc.update("UPDATE ai_generation_item SET questionId=?,questionVersion=1 WHERE id=?", questionId, id);
                Map<String, Object> input = JSONUtil.toBean(String.valueOf(task.get("inputSnapshot")), Map.class);
                Map<String, Object> answerInput = new LinkedHashMap<>();
                answerInput.put("title", output); answerInput.put("content", output); answerInput.put("direction", task.get("directionCode")); answerInput.put("notes", input.get("notes")); answerInput.put("overwriteExisting", input.get("overwriteExisting"));
                jdbc.update("UPDATE ai_generation_item SET questionId=?,questionVersion=1,inputSnapshot=? WHERE dependsOnItemId=? AND status='QUEUED'", questionId, JSONUtil.toJsonStr(answerInput), id);
                outbox(questionId, 1);
            } else {
                questionId = number(item, "questionId");
                Map<String, Object> question = one("SELECT * FROM question WHERE id=? AND isDelete=0 FOR UPDATE", questionId);
                if (question == null || !Objects.equals(nullableNumber(question.get("contentVersion")), nullableNumber(item.get("questionVersion")))) {
                    jdbc.update("UPDATE ai_generation_item SET status='CONFLICT',errorCode='QUESTION_CHANGED',errorMessage='题目已修改，请重新生成',leaseUntil=NULL WHERE id=?", id);
                    refresh(taskId); return null;
                }
                Long next = jdbc.queryForObject("SELECT COALESCE(MAX(versionNo),0)+1 FROM question_answer_version WHERE questionId=?", Long.class, questionId);
                insert("INSERT INTO question_answer_version(questionId,versionNo,questionVersion,generationItemId,markdown,createdBy) VALUES(?,?,?,?,?,?)", questionId, next, item.get("questionVersion"), id, output, task.get("adminId"));
            }
            jdbc.update("UPDATE ai_generation_item SET status='SUCCEEDED',leaseUntil=NULL,errorCode=NULL,errorMessage=NULL WHERE id=?", id);
            refresh(taskId);
            return null;
        });
    }

    public void fail(long id, long version, String owner, String code, boolean retryable) {
        fail(id, version, owner, code, retryable, null);
    }
    public void fail(long id, long version, String owner, String code, boolean retryable, Integer retryAfter) {
        Map<String, Object> initial = item(id);
        long delay = Math.min(3600, 5L << Math.min(9, (int) number(initial, "attemptCount")));
        delay += java.util.concurrent.ThreadLocalRandom.current().nextLong(1, 10);
        final long wait = Math.max(delay, retryAfter == null ? 0 : Math.min(86400, retryAfter));
        tx.execute(s -> {
            long taskId = number(initial, "taskId"); lockTask(taskId);
            jdbc.update("UPDATE ai_generation_item SET status=IF(? AND attemptCount<?,'QUEUED','FAILED'),nextRunAt=DATE_ADD(NOW(),INTERVAL ? SECOND),errorCode=?,errorMessage='生成失败，请检查配置或重新生成',leaseUntil=NULL WHERE id=? AND version=? AND leaseOwner=? AND status='RUNNING' AND leaseUntil>NOW()", retryable, attempts(), wait, code, id, version, owner);
            refresh(taskId); return null;
        });
    }

    public void refresh(long taskId) {
        jdbc.update("UPDATE ai_generation_item i JOIN ai_generation_item p ON p.id=i.dependsOnItemId SET i.status='DEPENDENCY_FAILED',i.errorCode='DEPENDENCY_FAILED',i.errorMessage='依赖题目未生成成功' WHERE i.taskId=? AND i.status='QUEUED' AND p.status IN ('FAILED','CONFLICT','DEPENDENCY_FAILED','CANCELED')", taskId);
        List<Map<String, Object>> counts = jdbc.queryForList("SELECT status,COUNT(*) AS n FROM ai_generation_item WHERE taskId=? GROUP BY status", taskId);
        long success = 0, failed = 0, active = 0;
        for (Map<String, Object> count : counts) {
            String status = String.valueOf(count.get("status")); long n = number(count, "n");
            if ("SUCCEEDED".equals(status)) success += n;
            else if ("QUEUED".equals(status) || "RUNNING".equals(status)) active += n;
            else failed += n;
        }
        String status = active > 0 ? "RUNNING" : failed == 0 ? "SUCCEEDED" : success > 0 ? "PARTIAL_FAILED" : "FAILED";
        jdbc.update("UPDATE ai_generation_task SET succeededCount=?,failedCount=?,status=IF(cancelRequested=1,'CANCELED',?),finishedAt=IF(?=0,NOW(),NULL) WHERE id=?", success, failed, status, active, taskId);
    }

    public void outbox(long questionId, long version) {
        jdbc.update("INSERT IGNORE INTO ai_outbox_event(eventKey,eventType,aggregateType,aggregateId,aggregateVersion,payload) VALUES(?,'QUESTION_CHANGED','QUESTION',?,?,?)", "question:" + questionId + ":" + version, questionId, version, "{\"questionId\":\"" + questionId + "\"}");
    }

    private void assertActive(long adminId, Long bankId, boolean lock) {
        Map<String, Object> admin = one("SELECT id FROM user WHERE id=? AND isDelete=0 AND userRole='admin'" + (lock ? " FOR UPDATE" : ""), adminId);
        if (admin == null) throw new IllegalStateException("管理员已失效");
        if (bankId != null && one("SELECT id FROM question_bank WHERE id=? AND isDelete=0" + (lock ? " FOR UPDATE" : ""), bankId) == null) throw new IllegalStateException("题库已失效");
    }

    private Map<String, Object> lockTask(long id) { return one("SELECT * FROM ai_generation_task WHERE id=? FOR UPDATE", id); }
    public Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }
    private long insert(String sql, Object... args) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }
    public static long number(Map<String, Object> map, String key) { return ((Number) map.get(key)).longValue(); }
    private static Long nullableNumber(Object value) { return value == null ? null : ((Number) value).longValue(); }
}
