package com.ljx.mianshiya.ai.worker;

import com.ljx.mianshiya.esdao.QuestionEsDao;
import com.ljx.mianshiya.model.dto.question.QuestionEsDTO;
import com.ljx.mianshiya.model.entity.Question;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

@Slf4j
@Component
public class GenerationOutboxWorker {
    private final JdbcTemplate jdbc;
    private final QuestionEsDao es;
    private final TransactionTemplate tx;
    private final Environment env;
    private final String owner = UUID.randomUUID().toString();
    public GenerationOutboxWorker(JdbcTemplate jdbc, QuestionEsDao es, PlatformTransactionManager manager, Environment env) {
        this.jdbc = jdbc; this.es = es; this.tx = new TransactionTemplate(manager); this.env = env;
        this.tx.setTimeout(10);
    }

    @Scheduled(fixedDelayString = "${ai.outbox-delay-ms:2000}")
    public synchronized void tick() {
        if (!env.getProperty("ai.outbox-enabled", Boolean.class, false)) return;
        try {
            List<Map<String, Object>> events = jdbc.queryForList("SELECT id FROM ai_outbox_event WHERE (status='PENDING' AND nextRunAt<=NOW()) OR (status='RUNNING' AND leaseUntil<NOW()) ORDER BY id LIMIT 20");
            for (Map<String, Object> event : events) publish(((Number) event.get("id")).longValue());
        } catch (RuntimeException e) { log.warn("AI Outbox扫描失败，事件保留待重试"); }
    }

    public void publish(long eventId) {
        int claimed = jdbc.update("UPDATE ai_outbox_event SET status='RUNNING',leaseOwner=?,leaseUntil=DATE_ADD(NOW(),INTERVAL 60 SECOND),version=version+1,attemptCount=attemptCount+1 WHERE id=? AND ((status='PENDING' AND nextRunAt<=NOW()) OR (status='RUNNING' AND leaseUntil<NOW()))", owner, eventId);
        if (claimed != 1) return;
        Long fence = jdbc.queryForObject("SELECT version FROM ai_outbox_event WHERE id=? AND leaseOwner=?", Long.class, eventId, owner);
        try {
            tx.execute(s -> {
                List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM ai_outbox_event WHERE id=? AND version=? AND leaseOwner=? AND status='RUNNING' AND leaseUntil>NOW() FOR UPDATE", eventId, fence, owner);
                if (rows.isEmpty()) return null;
                long questionId = ((Number) rows.get(0).get("aggregateId")).longValue();
                // 按题目行锁串行化本消费者，始终发布当前状态而不是陈旧payload。
                List<Question> questions = jdbc.query("SELECT * FROM question WHERE id=? FOR UPDATE", new BeanPropertyRowMapper<>(Question.class), questionId);
                if (questions.isEmpty() || Integer.valueOf(1).equals(questions.get(0).getIsDelete()) || !"APPROVED".equals(questions.get(0).getReviewStatus())) {
                    es.deleteById(questionId);
                } else es.save(QuestionEsDTO.objToDto(questions.get(0)));
                jdbc.update("UPDATE ai_outbox_event SET status='PUBLISHED',publishedAt=NOW(),leaseUntil=NULL,errorMessage=NULL WHERE id=? AND version=? AND leaseOwner=?", eventId, fence, owner);
                return null;
            });
        } catch (RuntimeException e) {
            jdbc.update("UPDATE ai_outbox_event SET status='PENDING',nextRunAt=DATE_ADD(NOW(),INTERVAL 30 SECOND),leaseUntil=NULL,errorMessage='索引同步失败，等待重试' WHERE id=? AND version=? AND leaseOwner=?", eventId, fence, owner);
        }
    }
}
