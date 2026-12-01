package com.ljx.mianshiya.ai.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ljx.mianshiya.ai.store.AiTaskStore;
import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** 请求规范化及编排；不在接口线程中调用模型。 */
@Service
public class GenerationApplicationService {
    public static final Map<String, String> DIRECTIONS;
    static {
        Map<String, String> directions = new LinkedHashMap<>();
        directions.put("JAVA", "Java"); directions.put("PYTHON", "Python");
        directions.put("JAVASCRIPT", "JavaScript"); directions.put("DATABASE", "数据库");
        directions.put("ALGORITHM", "算法"); DIRECTIONS = Collections.unmodifiableMap(directions);
    }
    private final AiTaskStore store;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Environment env;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.ljx.mianshiya.manager.AiManager aiManager;

    public GenerationApplicationService(AiTaskStore store, JdbcTemplate jdbc, ObjectMapper json, Environment env) {
        this.store = store; this.jdbc = jdbc; this.json = json; this.env = env;
    }

    public Map<String, Object> config() {
        List<Map<String, Object>> directions = new ArrayList<>();
        DIRECTIONS.forEach((code, label) -> directions.add(map("code", code, "label", label)));
        return map("enabled", enabled(),
                "workerEnabled", env.getProperty("ai.worker-enabled", Boolean.class, false),
                "outboxEnabled", env.getProperty("ai.outbox-enabled", Boolean.class, false),
                "directions", directions, "maxCount", maxCount());
    }

    public Map<String, Object> questions(long adminId, String key, GenerationRequests.Questions request) {
        available(); validateKey(key);
        if (request == null) fail("请求不能为空");
        String description = text(request.getDescription(), 2000, true, "需求描述");
        String direction = text(request.getDirectionCode(), 64, true, "方向").toUpperCase(Locale.ROOT);
        if (!DIRECTIONS.containsKey(direction)) fail("不支持的方向");
        int count = request.getCount() == null ? 20 : request.getCount();
        if (count < 1 || count > maxCount()) fail("数量必须为1至" + maxCount() + "的整数");
        long bankId = positive(request.getQuestionBankId());
        String notes = text(request.getNotes(), 2000, false, "补充说明");
        boolean withAnswers = Boolean.TRUE.equals(request.getGenerateAnswers());
        Map<String, Object> input = map("description", description, "directionCode", direction,
                "count", count, "questionBankId", bankId, "notes", notes, "generateAnswers", withAnswers,
                "overwriteExisting", false);
        String type = withAnswers ? "QUESTIONS_WITH_ANSWERS" : "QUESTIONS";
        String snapshot = encode(input);
        String inputHash = hash(type + ":" + snapshot);
        Map<String, Object> replay = replay(adminId, key, inputHash);
        if (replay != null) return replay;
        if (jdbc.queryForObject("select count(*) from question_bank where id=? and isDelete=0", Long.class, bankId) == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "题库不存在");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (int sequence = 1; sequence <= count; sequence++) {
            items.add(map("itemType", "QUESTION", "sequenceNo", sequence));
            if (withAnswers) items.add(map("itemType", "ANSWER", "sequenceNo", sequence,
                    "dependsOnSequenceNo", sequence));
        }
        return submit(adminId, key, type, bankId, direction, snapshot, inputHash, count, items);
    }

    public Map<String, Object> answers(long adminId, String key, GenerationRequests.Answers request) {
        available(); validateKey(key);
        if (request == null || request.getQuestionIds() == null || request.getQuestionIds().isEmpty()
                || request.getQuestionIds().size() > maxCount()) fail("题目ID数量必须为1至" + maxCount());
        SortedSet<Long> ids = new TreeSet<>();
        for (Long id : request.getQuestionIds()) ids.add(positive(id));
        String notes = text(request.getNotes(), 2000, false, "补充说明");
        boolean overwrite = Boolean.TRUE.equals(request.getOverwriteExisting());
        Map<String, Object> input = map("questionIds", ids, "notes", notes, "overwriteExisting", overwrite);
        String snapshot = encode(input);
        String inputHash = hash("ANSWERS:" + snapshot);
        Map<String, Object> replay = replay(adminId, key, inputHash);
        if (replay != null) return replay;
        List<Map<String, Object>> items = new ArrayList<>();
        int sequence = 0;
        for (long id : ids) {
            List<Map<String, Object>> rows = jdbc.queryForList("select id,title,content,tags,answer,contentVersion from question where id=? and isDelete=0", id);
            if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "指定题目不存在");
            Map<String, Object> question = rows.get(0);
            if (!overwrite && question.get("answer") != null && !question.get("answer").toString().trim().isEmpty()) fail("题目已有答案，请明确允许生成替换候选");
            Map<String, Object> questionInput = map("title", question.get("title"), "content", question.get("content"),
                    "direction", question.get("tags"), "notes", notes, "overwriteExisting", overwrite);
            items.add(map("itemType", "ANSWER", "sequenceNo", ++sequence, "questionId", id,
                    "questionVersion", question.get("contentVersion"), "inputSnapshot", encode(questionInput)));
        }
        return submit(adminId, key, "ANSWERS", null, null, snapshot, inputHash, ids.size(), items);
    }

    private Map<String, Object> replay(long adminId, String key, String inputHash) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "select id,inputHash,status from ai_generation_task where adminId=? and idempotencyKey=?", adminId, key);
        if (existing.isEmpty()) return null;
        Map<String, Object> task = existing.get(0);
        if (!Objects.equals(inputHash, task.get("inputHash"))) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "幂等键已用于不同请求");
        }
        return map("taskId", String.valueOf(task.get("id")), "status", task.get("status"));
    }

    private Map<String, Object> submit(long adminId, String key, String type, Long bank, String direction,
                                        String snapshot, String inputHash, int count, List<Map<String, Object>> items) {
        // 任务调用额度上限；Worker在每次提供商调用前原子扣除，未知费用不退还。
        BigDecimal unit = env.getProperty("ai.reservation-per-item", BigDecimal.class, new BigDecimal("1.00"));
        if (unit.signum() <= 0) throw new BusinessException(ErrorCode.OPERATION_ERROR, "AI预算配置无效");
        long id = store.createTask(adminId, key, inputHash, type, bank, direction,
                snapshot, count, env.getProperty("ai.prompt-version", "v1"), unit.multiply(BigDecimal.valueOf(items.size())), items);
        return map("taskId", String.valueOf(id), "status", store.task(id).get("status"));
    }

    public static long positive(Long id) { if (id == null || id <= 0) fail("ID必须为正整数"); return id; }
    public static void pagination(long current, long size) {
        if (current < 1 || current > 1000000 || size < 1 || size > 100) fail("分页参数超出范围");
    }
    public static void validateKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) fail("请提供合法的Idempotency-Key");
    }
    public static String text(String value, int max, boolean required, String label) {
        String normalized = value == null ? "" : value.trim();
        if ((required && normalized.isEmpty()) || normalized.length() > max || normalized.indexOf('\0') >= 0) fail(label + "格式或长度无效");
        return normalized;
    }
    public String encode(Object input) {
        try { return json.writeValueAsString(input); }
        catch (JsonProcessingException exception) { throw new BusinessException(ErrorCode.PARAMS_ERROR, "请求无法编码"); }
    }
    private boolean enabled() {
        return env.getProperty("ai.enabled", Boolean.class, false) && (aiManager == null || aiManager.isAvailable());
    }
    private int maxCount() { return Math.max(1, Math.min(50, env.getProperty("ai.max-count", Integer.class, 50))); }
    private void available() { if (!enabled()) throw new BusinessException(ErrorCode.OPERATION_ERROR, "AI生成暂未启用"); }
    public static void fail(String message) { throw new BusinessException(ErrorCode.PARAMS_ERROR, message); }
    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> value = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) value.put((String) pairs[i], pairs[i + 1]);
        return value;
    }
    public static String hash(String input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(); for (byte b : bytes) result.append(String.format("%02x", b & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
