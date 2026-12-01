package com.ljx.mianshiya.ai.application;

import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.*;

/** 审核短事务。生成结果与正式公开答案分离，覆盖须显式授权且保留历史。 */
@Service
public class AiReviewService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    public AiReviewService(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager manager) {
        this.jdbc = jdbc; this.transactions = new TransactionTemplate(manager);
    }

    public Map<String, Object> question(long id) {
        return required("select id,title,content,contentVersion,reviewStatus from question where id=? and isDelete=0", id);
    }
    public Map<String, Object> answer(long id) {
        return required("select id,questionId,versionNo,questionVersion,markdown,reviewStatus from question_answer_version where id=?", id);
    }

    public void reviewQuestion(long id, long admin, GenerationRequests.Review request) {
        validate(request);
        transactions.execute(status -> {
            requireAdministrator(admin);
            Map<String, Object> question = required("select * from question where id=? and isDelete=0 for update", id);
            checkVersion(question.get("contentVersion"), request.getExpectedVersion());
            String target = request.getApproved() ? "APPROVED" : "REJECTED";
            if (target.equals(question.get("reviewStatus"))) return null;
            if (!"PENDING".equals(question.get("reviewStatus"))) conflict("题目已审核，请刷新后处理");
            // 审核不改变题干版本，避免使组合任务已生成的题解快照失效。
            // Outbox消费者读取数据库当前状态，不按同版本旧payload覆盖索引。
            long version = ((Number) question.get("contentVersion")).longValue();
            jdbc.update("update question set reviewStatus=?,reviewedBy=?,reviewedAt=now(),reviewComment=?,contentVersion=? where id=?",
                    target, admin, request.getComment(), version, id);
            event(id, version, "QUESTION_REVIEWED"); return null;
        });
    }

    public void reviewAnswer(long id, long admin, GenerationRequests.Review request) {
        validate(request);
        transactions.execute(status -> {
            requireAdministrator(admin);
            // 固定顺序先锁题目再锁版本，与手工编辑一致，避免交叉死锁。
            Map<String, Object> initial = answer(id);
            long questionId = ((Number) initial.get("questionId")).longValue();
            Map<String, Object> question = required("select * from question where id=? and isDelete=0 for update", questionId);
            Map<String, Object> candidate = required("select * from question_answer_version where id=? for update", id);
            checkVersion(candidate.get("questionVersion"), request.getExpectedVersion());
            String target = request.getApproved() ? "APPROVED" : "REJECTED";
            if (target.equals(candidate.get("reviewStatus"))) return null;
            if (!"PENDING".equals(candidate.get("reviewStatus"))) conflict("题解已审核，请刷新后处理");
            if (request.getApproved()) {
                checkVersion(question.get("contentVersion"), request.getExpectedVersion());
                String existing = Objects.toString(question.get("answer"), "");
                if (!existing.trim().isEmpty() && !Boolean.TRUE.equals(request.getOverwriteExisting())) fail("已有答案，发布替换须明确确认");
                String markdown = Objects.toString(candidate.get("markdown"), "");
                if (markdown.isEmpty() || markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 60000) fail("题解超过正式答案字段安全长度");
                if (!existing.trim().isEmpty()) {
                    Long next = jdbc.queryForObject("select coalesce(max(versionNo),0)+1 from question_answer_version where questionId=?", Long.class, questionId);
                    jdbc.update("insert into question_answer_version(questionId,versionNo,questionVersion,sourceType,markdown,reviewStatus,createdBy,reviewedBy,reviewedAt) values(?,?,?,'MANUAL',?,'APPROVED',?,?,now())",
                            questionId, next, question.get("contentVersion"), existing, admin, admin);
                }
                long version = ((Number) question.get("contentVersion")).longValue() + 1;
                jdbc.update("update question set answer=?,contentVersion=?,editTime=now() where id=?", markdown, version, questionId);
                event(questionId, version, "ANSWER_PUBLISHED");
            }
            jdbc.update("update question_answer_version set reviewStatus=?,reviewedBy=?,reviewedAt=now(),reviewComment=? where id=?",
                    target, admin, request.getComment(), id);
            return null;
        });
    }

    private void requireAdministrator(long admin) {
        if (jdbc.queryForList("select id from user where id=? and userRole='admin' and isDelete=0 for update", admin).isEmpty()) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
        }
    }
    private void event(long id, long version, String type) {
        jdbc.update("insert into ai_outbox_event(eventKey,eventType,aggregateType,aggregateId,aggregateVersion,payload) values(?,?,'QUESTION',?,?,?)",
                type + ":" + id + ":" + version, type, id, version, "{\"questionId\":\"" + id + "\"}");
    }
    private Map<String, Object> required(String sql, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "题目或题解不存在");
        return rows.get(0);
    }
    private void validate(GenerationRequests.Review request) {
        if (request == null || request.getApproved() == null || request.getExpectedVersion() == null || request.getExpectedVersion() < 1) fail("审核结论与预期版本不能为空");
        request.setComment(text(request.getComment(), 1024, false, "审核意见"));
    }
    private void checkVersion(Object current, Long expected) {
        if (!(current instanceof Number) || ((Number) current).longValue() != expected) conflict("内容版本已变化，请刷新后重新生成或审核");
    }
    private void conflict(String message) { throw new BusinessException(ErrorCode.OPERATION_ERROR, message); }
}
