package com.ljx.mianshiya.ai.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ljx.mianshiya.ai.core.AiCallException;
import com.ljx.mianshiya.ai.core.AiCallObserver;
import com.ljx.mianshiya.ai.core.AiResult;
import com.ljx.mianshiya.config.AiConfig;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.ljx.mianshiya.ai.store.InterviewStore.number;

/** 每次请求前检查用户积分，返回后按实际token扣分；保留独立费用审计。 */
@Service
public class InterviewCallObserverFactory {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final InterviewStore store;
    private final AiConfig ai;
    private final AiCallBudget credits;

    public InterviewCallObserverFactory(InterviewStore store, AiConfig ai, AiCallBudget credits) {
        this.store = store;
        this.ai = ai;
        this.credits = credits;
    }

    public AiCallObserver.Scope bind(Map<String, Object> job) {
        return AiCallObserver.bind(new Observer(new HashMap<>(job)));
    }

    private final class Observer implements AiCallObserver {
        private final Map<String, Object> claim;
        private String traceId;
        private String activeProvider;
        private long startedNanos;

        private Observer(Map<String, Object> claim) { this.claim = claim; }

        @Override
        public void before(String provider, String model, BigDecimal worstCost) {
            if (traceId != null) throw failure("AI_AUDIT_CALL_IN_PROGRESS");
            AiConfig.Provider route = ai.getProviders().get(provider);
            if (route == null || !Objects.equals(model, route.getModel()) || !text(route.getPriceVersion(), 64))
                throw failure("AI_PRICE_UNCONFIGURED");
            if (worstCost == null || worstCost.signum() < 0) throw failure("AI_PRICE_UNCONFIGURED");
            // 旧预留字段保留兼容审计，不再参与准入或扣费。
            BigDecimal reservation = BigDecimal.ZERO;
            String nextTrace = UUID.randomUUID().toString();
            Map<String, Object> identity = store.one("SELECT userId FROM ai_interview_session WHERE id=?", claim.get("sessionId"));
            if (identity == null) throw failure("INTERVIEW_SESSION_CLOSED");
            store.transaction(() -> {
                // 与START/END保持用户→房间→作业的锁顺序，避免用户key丢失时漏掉并发提交的floor。
                store.userLock(number(identity, "userId"));
                Map<String, Object> room = store.one("SELECT * FROM ai_interview_session WHERE id=? FOR UPDATE", claim.get("sessionId"));
                if (room == null || number(room, "isDelete") != 0) throw failure("INTERVIEW_SESSION_CLOSED");
                Map<String, Object> job = store.one("SELECT * FROM ai_interview_job WHERE id=? AND sessionId=? AND status='RUNNING' AND leaseOwner=? AND fenceVersion=? AND leaseUntil>NOW() FOR UPDATE",
                        claim.get("id"), claim.get("sessionId"), claim.get("leaseOwner"), claim.get("fenceVersion"));
                validateClaim(room, job);
                validateRoute(job, provider, model, route.getPriceVersion());
                if (!"CNY".equals(room.get("currency"))) throw failure("BUDGET_CURRENCY_INVALID");
                credits.check(number(room, "userId"));
                if (store.jdbc().update("UPDATE ai_interview_session SET reservedCost=reservedCost+? WHERE id=?", reservation, room.get("id")) != 1)
                    throw failure("AI_AUDIT_FAILED");
                Long attempt = store.jdbc().queryForObject("SELECT COALESCE(MAX(attemptNo),0)+1 FROM ai_interview_call_log WHERE jobId=?", Long.class, job.get("id"));
                store.insert("INSERT INTO ai_interview_call_log(sessionId,jobId,attemptNo,callPurpose,traceId,provider,model,status,stage,fenceVersion,reservedCost,currency,pricingVersion,promptVersion,contextHash) VALUES(?,?,?,?,?,?,?,'STARTED','STARTED',?,?,'CNY',?,?,?)",
                        room.get("id"), job.get("id"), attempt, job.get("jobType"), nextTrace, provider, model,
                        job.get("fenceVersion"), reservation, route.getPriceVersion(), job.get("promptVersion"), job.get("contextHash"));
                return null;
            });
            traceId = nextTrace;
            activeProvider = provider;
            startedNanos = System.nanoTime();
        }

        @Override
        public void after(String provider, AiResult result, AiCallException error) {
            if (traceId == null || !Objects.equals(activeProvider, provider)) throw failure("AI_AUDIT_STATE_INVALID");
            boolean unknown = result == null && (error == null || !Arrays.asList("AI_CONFIG_ERROR",
                    "MULTI_MESSAGE_UNSUPPORTED", "AI_AUTH_ERROR", "AI_REQUEST_REJECTED", "RATE_LIMITED",
                    "CONTENT_REFUSED").contains(error.getCode()));
            String status = unknown ? "UNKNOWN" : error == null ? "SUCCESS" : "FAILED";
            BigDecimal cost = result == null ? null : result.getEstimatedCost();
            if (cost != null && cost.signum() < 0) throw failure("AI_USAGE_INVALID");
            boolean usageUnknown = unknown || cost == null || result == null
                    || result.getInputTokens() == null || result.getOutputTokens() == null;
            Map<String,Object> identity=store.one("SELECT userId FROM ai_interview_session WHERE id=?",claim.get("sessionId"));
            if(identity==null) throw failure("AI_AUDIT_FAILED");
            try {
                credits.settle(number(identity,"userId"),traceId,result);
            } finally {
            store.transaction(() -> {
                // 审计真实请求不受后续END或租约过期影响，但绝不重新激活作业或提交输出。
                Map<String, Object> room = store.one("SELECT id FROM ai_interview_session WHERE id=? FOR UPDATE", claim.get("sessionId"));
                if (room == null) throw failure("AI_AUDIT_FAILED");
                int changed = store.jdbc().update("UPDATE ai_interview_call_log SET status=?,stage=?,providerRequestId=?,inputTokens=?,outputTokens=?,latencyMs=?,estimatedCost=?,errorCode=? WHERE traceId=? AND status='STARTED'",
                        status, result == null ? "REQUEST_SENT" : "RESPONSE_RECEIVED",
                        result == null ? null : result.getRequestId(), result == null ? null : result.getInputTokens(),
                        result == null ? null : result.getOutputTokens(), (System.nanoTime() - startedNanos) / 1000000,
                        cost, error == null ? null : error.getCode(), traceId);
                if (changed != 1) throw failure("AI_AUDIT_FAILED");
                if (store.jdbc().update("UPDATE ai_interview_session SET estimatedCost=estimatedCost+?,usageUnknown=GREATEST(usageUnknown,?) WHERE id=?",
                        cost == null ? BigDecimal.ZERO : cost, usageUnknown ? 1 : 0, claim.get("sessionId")) != 1)
                    throw failure("AI_AUDIT_FAILED");
                return null;
            });
            }
            traceId = null;
            activeProvider = null;
        }

        private void validateClaim(Map<String, Object> room, Map<String, Object> job) {
            if (job == null || "SAVED".equals(job.get("outputState")) || "APPLIED".equals(job.get("outputState")))
                throw failure("INTERVIEW_JOB_STALE");
            boolean report = "REPORT".equals(job.get("jobType"));
            if (report ? !"ENDED".equals(room.get("status")) || number(room, "reportJobId") != number(job, "id")
                    || number(room, "finalTranscriptSeq") != number(job, "contextEndSeq")
                    : !"IN_PROGRESS".equals(room.get("status")) || room.get("endRequestedAt") != null
                    || number(room, "activeJobId") != number(job, "id")
                    || number(room, "version") != number(job, "expectedSessionVersion")
                    || number(room, "lastCommittedSeq") != number(job, "contextEndSeq"))
                throw failure("INTERVIEW_JOB_STALE");
            if (!Objects.equals(job.get("contextHash"), claim.get("contextHash"))
                    || !(job.get("contextHash") instanceof String)
                    || !((String) job.get("contextHash")).matches("[0-9a-f]{64}")
                    || !text(job.get("promptVersion"), 64)) throw failure("INTERVIEW_CONTEXT_INVALID");
        }
    }

    private static void validateRoute(Map<String, Object> job, String provider, String model, String pricingVersion) {
        try {
            Map<?, ?> snapshot = JSON.readValue(String.valueOf(job.get("routeSnapshot")), Map.class);
            if (!Objects.equals(snapshot.get("provider"), provider) || !Objects.equals(snapshot.get("model"), model)
                    || !Objects.equals(snapshot.get("pricingVersion"), pricingVersion) || !"CNY".equals(snapshot.get("currency")))
                throw failure("INTERVIEW_ROUTE_CHANGED");
        } catch (AiCallException e) { throw e; }
        catch (Exception e) { throw failure("INTERVIEW_ROUTE_INVALID"); }
    }

    private static boolean text(Object value, int max) {
        return value instanceof String && !((String) value).trim().isEmpty() && ((String) value).length() <= max;
    }

    private static AiCallException failure(String code) { return new AiCallException(code, false, null); }
}
