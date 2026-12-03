package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;
import java.util.function.Supplier;

@Repository
public class InterviewStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public InterviewStore(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager manager) { this.jdbc = jdbc; this.tx = new TransactionTemplate(manager); }
    // Repository beans may be CGLIB proxies: callers must never read their instance fields directly.
    public JdbcTemplate jdbc() { return jdbc; }
    public <T> T transaction(Supplier<T> action) { return tx.execute(s -> action.get()); }
    public Map<String,Object> one(String sql, Object... args) {
        List<Map<String,Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public Map<String,Object> session(long user, long id, boolean lock) {
        Map<String,Object> row = one("SELECT * FROM ai_interview_session WHERE id=? AND userId=? AND isDelete=0" + (lock ? " FOR UPDATE" : ""), id, user);
        if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "SESSION_NOT_ACCESSIBLE");
        return row;
    }
    public void userLock(long user) {
        if (one("SELECT id FROM user WHERE id=? AND isDelete=0 FOR UPDATE", user) == null)
            throw new BusinessException(ErrorCode.NOT_LOGIN_ERROR);
    }
    public long insert(String sql, Object... args) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(c -> { PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i=0;i<args.length;i++) ps.setObject(i+1,args[i]); return ps; }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }
    public long message(Map<String,Object> room, String role, String type, String content, Long job, Integer question) {
        long seq = number(room, "nextSeq");
        long id = insert("INSERT INTO ai_interview_message(sessionId,userId,seq,role,messageType,content,contentHash,jobId,questionNo) VALUES(?,?,?,?,?,?,?,?,?)",
            room.get("id"), room.get("userId"), seq, role, type, content, hash(content), job, question);
        jdbc.update("UPDATE ai_interview_session SET nextSeq=?,lastCommittedSeq=? WHERE id=?", seq+1,seq,room.get("id"));
        room.put("nextSeq",seq+1); room.put("lastCommittedSeq",seq);
        return id;
    }
    public static long number(Map<String,Object> row, String key) { Object value=row.get(key); return value==null ? 0 : ((Number)value).longValue(); }
    public static String hash(String text) {
        try {
            byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(); for(byte b:bytes) result.append(String.format("%02x",b & 255)); return result.toString();
        } catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
