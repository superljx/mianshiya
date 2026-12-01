package com.ljx.mianshiya.ai;

import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.ThrowUtils;
import com.ljx.mianshiya.model.entity.Question;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/** 手工编辑与 AI 发布必须共同持有 question 行锁。 */
@Component
public class QuestionVersionGuard {
    private final JdbcTemplate jdbc;

    public QuestionVersionGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean updateManual(Question patch, Long actorId, Long expectedVersion) {
        List<Question> rows = jdbc.query("SELECT * FROM question WHERE id = ? AND isDelete = 0 FOR UPDATE",
                new BeanPropertyRowMapper<>(Question.class), patch.getId());
        ThrowUtils.throwIf(rows.isEmpty(), ErrorCode.NOT_FOUND_ERROR);
        Question old = rows.get(0);
        long version = old.getContentVersion();
        ThrowUtils.throwIf(expectedVersion != null && expectedVersion != version,
                ErrorCode.OPERATION_ERROR, "题目版本已变化，请刷新后重试");
        String title = patch.getTitle() == null ? old.getTitle() : patch.getTitle();
        String content = patch.getContent() == null ? old.getContent() : patch.getContent();
        String tags = patch.getTags() == null ? old.getTags() : patch.getTags();
        String answer = patch.getAnswer() == null ? old.getAnswer() : patch.getAnswer();
        boolean changed = !Objects.equals(title, old.getTitle()) || !Objects.equals(content, old.getContent())
                || !Objects.equals(tags, old.getTags());
        boolean answerChanged = !Objects.equals(answer, old.getAnswer());
        if (answerChanged && old.getAnswer() != null) {
            Long next = jdbc.queryForObject("SELECT COALESCE(MAX(versionNo), 0) + 1 FROM question_answer_version WHERE questionId = ?",
                    Long.class, patch.getId());
            jdbc.update("INSERT INTO question_answer_version (questionId, versionNo, questionVersion, sourceType, markdown, reviewStatus, createdBy, reviewedBy, reviewedAt, reviewComment) VALUES (?, ?, ?, 'MANUAL', ?, 'APPROVED', ?, ?, NOW(), '手工编辑前的正式答案快照')",
                    patch.getId(), next, version, old.getAnswer(), actorId, actorId);
        }
        // 答案变动同样推进版本，使已经生成的旧候选不能覆盖人工更新。
        long nextVersion = changed || answerChanged ? version + 1 : version;
        boolean updated = jdbc.update("UPDATE question SET title = ?, content = ?, tags = ?, answer = ?, contentVersion = ?, contentFingerprint = ?, editTime = NOW() WHERE id = ? AND contentVersion = ? AND isDelete = 0",
                title, content, tags, answer, nextVersion,
                changed ? null : old.getContentFingerprint(), patch.getId(), version) == 1;
        ThrowUtils.throwIf(!updated, ErrorCode.OPERATION_ERROR, "题目版本已变化，请刷新后重试");
        if (changed || answerChanged) {
            jdbc.update("INSERT IGNORE INTO ai_outbox_event (eventKey, eventType, aggregateType, aggregateId, aggregateVersion, payload) VALUES (?, 'QUESTION_MANUAL_UPDATED', 'QUESTION', ?, ?, ?)",
                    "question:manual:" + patch.getId() + ":" + nextVersion,
                    patch.getId(), nextVersion, "{\"questionId\":\"" + patch.getId() + "\"}");
        }
        return true;
    }
}
