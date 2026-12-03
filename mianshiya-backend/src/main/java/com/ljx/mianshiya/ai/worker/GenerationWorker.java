package com.ljx.mianshiya.ai.worker;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.ljx.mianshiya.ai.core.*;
import com.ljx.mianshiya.ai.store.AiCallBudget;
import com.ljx.mianshiya.ai.store.AiTaskStore;
import com.ljx.mianshiya.config.AiConfig;
import com.ljx.mianshiya.manager.AiManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import javax.annotation.PreDestroy;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

@Slf4j
@Component
public class GenerationWorker {
    private final AiTaskStore store;
    private final AiManager manager;
    private final PromptRegistry prompts;
    private final OutputValidator validator;
    private final AiCallBudget budget;
    private final JdbcTemplate jdbc;
    private final Environment env;
    private final AiConfig config;
    private final StringRedisTemplate redis;
    private final ThreadPoolExecutor executor;
    private final Semaphore slots;
    private final String owner = UUID.randomUUID().toString();
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "ai-lease-heartbeat"); thread.setDaemon(true); return thread;
    });
    public GenerationWorker(AiTaskStore store, AiManager manager, PromptRegistry prompts, OutputValidator validator,
                            AiCallBudget budget, JdbcTemplate jdbc, Environment env, AiConfig config, StringRedisTemplate redis) {
        this.store = store; this.manager = manager; this.prompts = prompts; this.validator = validator;
        this.budget = budget; this.jdbc = jdbc; this.env = env; this.config = config; this.redis = redis;
        int concurrency = Math.max(1, Math.min(16, config.getWorkerConcurrency()));
        this.slots = new Semaphore(concurrency);
        this.executor = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(concurrency), r -> { Thread t = new Thread(r, "ai-generation"); t.setDaemon(true); return t; });
    }
    @javax.annotation.PostConstruct
    public void logExecutionMode() {
        log.info("AI执行配置 enabled={} workerEnabled={} providerAvailable={}",
                config.isEnabled(), config.isWorkerEnabled(), manager.isAvailable());
        if (config.isEnabled() && !config.isWorkerEnabled()) {
            log.warn("AI Worker已停用：当前实例只接受任务入队，不调用模型；启用后将处理积压任务并可能计费");
        }
    }

    private int lease() { return Math.max(30, config.getLeaseSeconds()); }

    @Scheduled(fixedDelayString = "${ai.worker-delay-ms:1000}")
    public synchronized void tick() {
        if (!config.isEnabled() || !config.isWorkerEnabled()) return;
        while (slots.tryAcquire()) {
            try {
                List<Map<String, Object>> batch = store.claimBatch(owner, lease(), Math.max(1, Math.min(10, config.getBatchSize())));
                if (batch.isEmpty()) { slots.release(); break; }
                executor.execute(() -> {
                    try { if (batch.size() == 1) execute(batch.get(0)); else executeBatch(batch); }
                    catch (RuntimeException e) { log.warn("AI执行失败，租约到期后恢复 itemId={}", batch.get(0).get("id")); }
                    finally { slots.release(); }
                });
            } catch (RuntimeException e) {
                slots.release(); log.warn("AI任务扫描失败，等待恢复，类型={}", e.getClass().getSimpleName()); break;
            }
        }
    }

    @SuppressWarnings("unchecked")
    public void executeBatch(List<Map<String, Object>> batch) {
        Map<String, Object> task = (Map<String, Object>) batch.get(0).get("task");
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(() -> {
            for (Map<String, Object> item : batch) {
                try { store.heartbeat(AiTaskStore.number(item,"id"), AiTaskStore.number(item,"version"), owner, lease()); }
                catch (RuntimeException e) { log.warn("AI批次心跳失败 itemId={}", item.get("id")); }
            }
        }, 10, 10, TimeUnit.SECONDS);
        try {
            if ("{}".equals(string(task.get("inputSnapshot")))) throw new AiCallException("SNAPSHOT_REMOVED", false, null);
            prompts.requireVersion(string(task.get("promptVersion")));
            Map<String, Object> input = JSONUtil.toBean(string(task.get("inputSnapshot")), Map.class);
            List<String> exclusions = jdbc.queryForList("SELECT title FROM question WHERE id IN (SELECT questionId FROM ai_generation_item WHERE taskId=? AND status='SUCCEEDED' AND itemType='QUESTION') ORDER BY id LIMIT 50", String.class, task.get("id"));
            AiPrompt prompt = prompts.question(string(task.get("directionCode")), string(input.get("description")), batch.size(), exclusions);
            if (!Objects.equals(prompt.getVersion(), string(task.get("promptVersion")))) throw new AiCallException("PROMPT_VERSION_MISMATCH", false, null);
            AiResult result;
            try (AiCallObserver.Scope scope = AiCallObserver.bind(observer(task, batch.get(0), prompt, batch))) {
                result = manager.generate("QUESTION", prompt.getSystem(), prompt.getUser());
            }
            List<String> outputs = validator.questions(result.getText(), batch.size());
            store.saveBatchOutput(batch, outputs, owner);
            for (int i=0;i<batch.size();i++) batch.get(i).put("outputContent", outputs.get(i));
            // 批次心跳覆盖所有逐项事务，未轮到的已暂存执行项仍保持租约。
            for (Map<String,Object> item : batch) execute(item);
        } catch (RuntimeException error) {
            logFailure("BATCH", task.get("id"), batch.get(0).get("id"), error);
            for (Map<String,Object> item : batch) {
                try { store.fail(AiTaskStore.number(item,"id"), AiTaskStore.number(item,"version"), owner,
                        error instanceof AiCallException ? ((AiCallException)error).getCode() : "PERSISTENCE_FAILED",
                        !(error instanceof AiCallException) || ((AiCallException)error).isRetryable(),
                        error instanceof AiCallException ? ((AiCallException)error).getRetryAfterSeconds() : null); }
                catch (RuntimeException e) { log.warn("AI批次失败状态待恢复 itemId={}", item.get("id")); }
            }
            return;
        } finally { heartbeat.cancel(false); }
    }

    @SuppressWarnings("unchecked")
    public void execute(Map<String, Object> item) {
        long id = AiTaskStore.number(item, "id"), version = AiTaskStore.number(item, "version");
        Map<String, Object> task = (Map<String, Object>) item.get("task");
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(() -> {
            try { store.heartbeat(id, version, owner, lease()); }
            catch (RuntimeException e) { log.warn("AI执行项心跳失败 itemId={}", id); }
        }, 10, 10, TimeUnit.SECONDS);
        try {
            if ("{}".equals(string(task.get("inputSnapshot"))) || !("RUNNING".equals(task.get("status")) || "QUEUED".equals(task.get("status")))) throw new AiCallException("TASK_NOT_EXECUTABLE", false, null);
            boolean question = "QUESTION".equals(item.get("itemType"));
            String output = (String) item.get("outputContent");
            if (output == null) {
                prompts.requireVersion(string(task.get("promptVersion")));
                Map<String, Object> input = JSONUtil.toBean(String.valueOf(question ? task.get("inputSnapshot") : item.get("inputSnapshot")), Map.class);
                AiPrompt prompt;
                if (question) {
                    List<String> exclusions = jdbc.queryForList("SELECT title FROM question WHERE id IN (SELECT questionId FROM ai_generation_item WHERE taskId=? AND status='SUCCEEDED' AND itemType='QUESTION') ORDER BY id LIMIT 50", String.class, task.get("id"));
                    prompt = prompts.question(string(task.get("directionCode")), string(input.get("description")), 1, exclusions);
                } else prompt = prompts.answer(string(input.get("title")), string(input.get("content")), string(input.get("direction")), string(input.get("notes")));
                if (!Objects.equals(prompt.getVersion(), string(task.get("promptVersion")))) throw new AiCallException("PROMPT_VERSION_MISMATCH", false, null);
                if (!store.heartbeat(id, version, owner, lease())) throw new AiCallException("LEASE_LOST", false, null);
                String cacheKey = question ? null : cacheKey(task, item, prompt);
                output = cacheGet(cacheKey);
                if (output != null) {
                    try { output = validator.answer(output); }
                    catch (AiCallException e) { output = null; }
                }
                if (output == null) {
                    AiResult result;
                    try (AiCallObserver.Scope scope = AiCallObserver.bind(observer(task, item, prompt, id, version))) {
                        result = manager.generate(question ? "QUESTION" : "ANSWER", prompt.getSystem(), prompt.getUser());
                    }
                    if (!"stop".equals(result.getFinishReason())) throw new AiCallException("OUTPUT_TRUNCATED", true, null);
                    output = question ? validator.questions(result.getText(), 1).get(0) : validator.answer(result.getText());
                    cachePut(cacheKey, output);
                } else {
                    long callId = startCall(task, item, prompt, "CACHE", "CACHE");
                    jdbc.update("UPDATE ai_call_log SET status='SUCCESS',cacheHit=1 WHERE id=?", callId);
                }
                store.saveOutput(id, version, owner, output);
            }
            String direction = string(task.get("directionCode"));
            String tag = "JAVA".equals(direction) ? "Java" : "PYTHON".equals(direction) ? "Python" : "JAVASCRIPT".equals(direction) ? "JavaScript" : "DATABASE".equals(direction) ? "数据库" : "算法";
            store.persistResult(id, version, owner, JSONUtil.toJsonStr(Collections.singletonList(tag)));
        } catch (AiCallException e) {
            logFailure("ITEM", task.get("id"), id, e);
            if ("DUPLICATE_QUESTION".equals(e.getCode())) store.saveOutput(id, version, owner, null);
            store.fail(id, version, owner, e.getCode(), e.isRetryable(), e.getRetryAfterSeconds());
        } catch (IllegalArgumentException e) {
            logFailure("ITEM", task.get("id"), id, e);
            store.fail(id, version, owner, "INVALID_INPUT", false);
        } catch (RuntimeException e) {
            logFailure("ITEM", task.get("id"), id, e);
            store.fail(id, version, owner, "PERSISTENCE_FAILED", true);
        } finally { heartbeat.cancel(false); }
    }

    private AiCallObserver observer(Map<String, Object> task, Map<String, Object> item, AiPrompt prompt, long id, long version) {
        return observer(task, item, prompt, Collections.singletonList(item));
    }
    private AiCallObserver observer(Map<String, Object> task, Map<String, Object> item, AiPrompt prompt, List<Map<String,Object>> batch) {
        return new AiCallObserver() {
            private long callId;
            public void before(String provider, String model, BigDecimal worstCost) {
                for (Map<String,Object> claimed : batch) store.authorizeCall(AiTaskStore.number(claimed,"id"), AiTaskStore.number(claimed,"version"), owner, lease());
                budget.check(AiTaskStore.number(task, "adminId"));
                callId = startCall(task, item, prompt, provider, model);
            }
            public void after(String provider, AiResult result, AiCallException error) {
                try {
                    budget.settle(AiTaskStore.number(task, "adminId"), Long.toString(callId), result);
                } finally {
                    String code = error == null ? null : error.getCode();
                    jdbc.update("UPDATE ai_call_log SET status=?,providerRequestId=?,latencyMs=?,inputTokens=?,outputTokens=?,estimatedCost=?,errorCode=?,errorMessage=? WHERE id=?",
                            error == null ? "SUCCESS" : "FAILED", result == null ? null : result.getRequestId(), result == null ? 0 : result.getLatencyMs(),
                            result == null ? null : result.getInputTokens(), result == null ? null : result.getOutputTokens(), result == null ? null : result.getEstimatedCost(),
                            code, error == null ? null : "模型调用失败，请检查安全运维日志", callId);
                    jdbc.update("UPDATE ai_generation_task SET estimatedCost=(SELECT COALESCE(SUM(estimatedCost),0) FROM ai_call_log WHERE taskId=?) WHERE id=?", task.get("id"), task.get("id"));
                }
            }
        };
    }
    private String cacheKey(Map<String, Object> task, Map<String, Object> item, AiPrompt prompt) {
        AiConfig.Provider primary = config.getProviders().get(config.getPrimaryProvider());
        AiConfig.Provider fallback = config.getProviders().get(config.getFallbackProvider());
        String route = config.getPrimaryProvider() + ":" + (primary == null ? "" : primary.getModel() + ":" + primary.getMaxInputTokens() + ":" + primary.getMaxOutputTokens()) + ":" + (config.isFallbackEnabled() ? config.getFallbackProvider() + ":" + (fallback == null ? "" : fallback.getModel() + ":" + fallback.getMaxInputTokens() + ":" + fallback.getMaxOutputTokens()) : "");
        return "ai:answer-cache:" + DigestUtil.sha256Hex(task.get("adminId") + ":" + item.get("questionId") + ":" + item.get("questionVersion") + ":" + prompt.getVersion() + ":" + route + ":" + prompt.getSystem() + ":" + prompt.getUser());
    }
    private String cacheGet(String key) {
        if (key == null || !env.getProperty("ai.answer-cache-enabled", Boolean.class, false)) return null;
        try { return redis.opsForValue().get(key); } catch (RuntimeException e) { return null; }
    }
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> CACHE_PUT = new org.springframework.data.redis.core.script.DefaultRedisScript<>(
            "local now=tonumber(redis.call('TIME')[1]); redis.call('ZREMRANGEBYSCORE',KEYS[1],'-inf',now); " +
            "if not redis.call('ZSCORE',KEYS[1],KEYS[2]) and redis.call('ZCARD',KEYS[1])>=tonumber(ARGV[3]) then return 0 end; " +
            "redis.call('SET',KEYS[2],ARGV[1],'EX',ARGV[2]); redis.call('ZADD',KEYS[1],now+tonumber(ARGV[2]),KEYS[2]); return 1", Long.class);
    private void cachePut(String key, String value) {
        if (key == null || !env.getProperty("ai.answer-cache-enabled", Boolean.class, false)) return;
        int ttl = Math.max(60, Math.min(86400, env.getProperty("ai.answer-cache-ttl-seconds", Integer.class, 3600)));
        int maximum = Math.max(1, Math.min(100000, env.getProperty("ai.answer-cache-max-entries", Integer.class, 1000)));
        try { redis.execute(CACHE_PUT, Arrays.asList("ai:answer-cache:index", key), value, String.valueOf(ttl), String.valueOf(maximum)); }
        catch (RuntimeException e) { log.warn("AI题解缓存写入失败，不影响持久化"); }
    }
    private long startCall(Map<String, Object> task, Map<String, Object> item, AiPrompt prompt, String provider, String model) {
        String trace = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_call_log(taskId,itemId,traceId,provider,model,promptVersion,promptHash,attemptNo,status) VALUES(?,?,?,?,?,?,?,?,'STARTED')", task.get("id"), item.get("id"), trace, provider, model, prompt.getVersion(), DigestUtil.sha256Hex(prompt.getSystem() + "\n" + prompt.getUser()), item.get("attemptCount"));
        return jdbc.queryForObject("SELECT id FROM ai_call_log WHERE traceId=?", Long.class, trace);
    }
    /** 不输出异常message/SQL参数/模型正文，保留类型、SQLState及代码位置用于定位。 */
    private static void logFailure(String stage, Object taskId, Object itemId, RuntimeException error) {
        StringBuilder trace = new StringBuilder();
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            trace.append(cause.getClass().getName());
            if (cause instanceof java.sql.SQLException) {
                java.sql.SQLException sql = (java.sql.SQLException) cause;
                trace.append(" SQLState=").append(sql.getSQLState()).append(" vendorCode=").append(sql.getErrorCode());
            }
            for (StackTraceElement frame : cause.getStackTrace()) {
                if (frame.getClassName().startsWith("com.ljx.mianshiya")) trace.append(" at ").append(frame);
            }
            trace.append("; ");
        }
        log.warn("AI_PROCESSING_FAILED stage={} taskId={} itemId={} code={} trace={}", stage, taskId, itemId,
                error instanceof AiCallException ? ((AiCallException) error).getCode() : "PERSISTENCE_FAILED", trace);
    }

    private static String string(Object v) { return v == null ? "" : String.valueOf(v); }
    @PreDestroy public void stop() { executor.shutdown(); heartbeats.shutdownNow(); }
}
