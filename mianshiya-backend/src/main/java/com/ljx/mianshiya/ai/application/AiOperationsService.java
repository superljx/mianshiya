package com.ljx.mianshiya.ai.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Map;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.map;

/** 管理员可读的聚合指标，不返回Prompt、输出原文或密钥。 */
@Service
public class AiOperationsService {
    private static final Logger LOG = LoggerFactory.getLogger(AiOperationsService.class);
    private final JdbcTemplate jdbc;
    private final Environment env;
    public AiOperationsService(JdbcTemplate jdbc, Environment env) { this.jdbc=jdbc; this.env=env; }

    public Map<String,Object> statistics(int days) {
        if (days < 1 || days > 90) GenerationApplicationService.fail("统计天数必须为1至90");
        List<Map<String,Object>> calls = jdbc.queryForList("select provider,model,promptVersion,status,count(*) as callCount,avg(latencyMs) as averageLatencyMs,sum(inputTokens) as inputTokens,sum(outputTokens) as outputTokens,sum(estimatedCost) as estimatedCost,sum(cacheHit) as cacheHits from ai_call_log where createTime>=date_sub(now(),interval ? day) group by provider,model,promptVersion,status", days);
        List<Map<String,Object>> quality = jdbc.queryForList("select t.directionCode,t.promptVersion,i.itemType,i.status,count(*) as itemCount from ai_generation_item i join ai_generation_task t on t.id=i.taskId where t.createTime>=date_sub(now(),interval ? day) group by t.directionCode,t.promptVersion,i.itemType,i.status", days);
        List<Map<String,Object>> reviews = jdbc.queryForList("select reviewStatus,count(*) as count from question_answer_version where sourceType='AI' and createTime>=date_sub(now(),interval ? day) group by reviewStatus", days);
        Long backlog = jdbc.queryForObject("select count(*) from ai_generation_item where status in ('QUEUED','RUNNING')", Long.class);
        Long outbox = jdbc.queryForObject("select count(*) from ai_outbox_event where status<>'PUBLISHED'", Long.class);
        // 仅统计API按窗口计算P95，避免高基数实时标签。使用LIMIT/OFFSET而非MySQL8窗口函数。
        Long count = jdbc.queryForObject("select count(*) from ai_call_log where createTime>=date_sub(now(),interval ? day)",Long.class,days);
        Long p95 = count == null || count == 0 ? null : jdbc.queryForObject("select latencyMs from ai_call_log where createTime>=date_sub(now(),interval ? day) order by latencyMs limit 1 offset ?",Long.class,days,Math.max(0,(long)Math.ceil(count*0.95)-1));
        return map("days",days,"calls",calls,"quality",quality,"answerReviews",reviews,"backlog",backlog,"outboxPending",outbox,"p95LatencyMs",p95);
    }

    /** 可选终态快照脱敏；分批更新，不删除业务题目/答案及幂等记录。 */
    @Scheduled(fixedDelayString="${ai.retention.interval-ms:3600000}")
    public void redactTerminalSnapshots() {
        if (!env.getProperty("ai.retention-enabled",Boolean.class,false)) return;
        int days=Math.max(30,env.getProperty("ai.snapshot-retention-days",Integer.class,30));
        try {
            jdbc.update("update ai_generation_item set inputSnapshot=null,outputContent=null where status in ('SUCCEEDED','CANCELED') and updateTime<date_sub(now(),interval ? day) and (inputSnapshot is not null or outputContent is not null) limit 100",days);
            jdbc.update("update ai_generation_task set inputSnapshot='{}' where status in ('SUCCEEDED','CANCELED') and finishedAt<date_sub(now(),interval ? day) and inputSnapshot<>'{}' limit 100",days);
            // 过期调用审计只清除明细，保留task.estimatedCost及幂等主记录；默认关闭且按批执行。
            if (env.getProperty("ai.call-log-purge-enabled",Boolean.class,false)) {
                int logDays=Math.max(90,env.getProperty("ai.call-log-retention-days",Integer.class,90));
                jdbc.update("delete from ai_call_log where createTime<date_sub(now(),interval ? day) and taskId in (select id from ai_generation_task where status in ('SUCCEEDED','CANCELED')) limit 100",logDays);
            }
        } catch(RuntimeException exception) { LOG.warn("AI_RETENTION_UNAVAILABLE category={}",exception.getClass().getSimpleName()); }
    }

    @Scheduled(fixedDelayString="${ai.monitor.interval-ms:60000}")
    public void monitor() {
        if (!env.getProperty("ai.enabled",Boolean.class,false)) return;
        try {
            // 调用前已持久化STARTED，进程崩溃后将超时未结算记录标为UNKNOWN，绝不自动退款。
            int uncertainAfter=Math.max(600,env.getProperty("ai.monitor.uncertain-call-seconds",Integer.class,600));
            jdbc.update("update ai_call_log set status='UNKNOWN',errorCode='PROCESS_INTERRUPTED',errorMessage='进程中断或调用状态未知，费用需对账' where status='STARTED' and createTime<date_sub(now(),interval ? second)",uncertainAfter);
            Long delayed=jdbc.queryForObject("select count(*) from ai_generation_item where status in ('QUEUED','RUNNING') and createTime<date_sub(now(),interval ? second)",Long.class,env.getProperty("ai.monitor.max-wait-seconds",Integer.class,600));
            Long failed=jdbc.queryForObject("select count(*) from ai_call_log where status='FAILED' and createTime>=date_sub(now(),interval 5 minute)",Long.class);
            if (delayed != null && delayed>0) LOG.error("AI_ALERT type=QUEUE_DELAY affectedItems={}",delayed);
            if (failed != null && failed>=env.getProperty("ai.monitor.failure-threshold",Integer.class,5)) LOG.error("AI_ALERT type=PROVIDER_FAILURE failuresInFiveMinutes={}",failed);
            Long events=jdbc.queryForObject("select count(*) from ai_outbox_event where status<>'PUBLISHED' and createTime<date_sub(now(),interval 5 minute)",Long.class);
            if(events != null && events>0) LOG.error("AI_ALERT type=OUTBOX_DELAY affectedEvents={}",events);
        } catch (RuntimeException exception) { LOG.warn("AI_MONITOR_UNAVAILABLE category={}",exception.getClass().getSimpleName()); }
    }
}
