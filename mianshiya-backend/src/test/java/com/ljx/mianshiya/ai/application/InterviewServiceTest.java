package com.ljx.mianshiya.ai.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ljx.mianshiya.ai.store.InterviewStore;
import com.ljx.mianshiya.ai.worker.InterviewWorker;
import com.ljx.mianshiya.config.InterviewConfig;
import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ljx.mianshiya.ai.application.InterviewService.map;

class InterviewServiceTest {
    private InterviewRequests.Create valid() {
        InterviewRequests.Create b=new InterviewRequests.Create();b.setDirectionCode("JAVA");b.setJobCode("JAVA_ENGINEER");b.setExperienceType("GRADUATE");b.setDifficulty("MEDIUM");b.setInterviewerStyle("PROFESSIONAL");return b;
    }
    @Test void validatesQuestionAndExperienceBounds() {
        InterviewRequests.Create b=valid();assertDoesNotThrow(() -> InterviewService.validate(b));
        b.setMaxQuestions(21);assertThrows(BusinessException.class,() -> InterviewService.validate(b));
        b.setMaxQuestions(1);b.setExperienceYears(1);assertThrows(BusinessException.class,() -> InterviewService.validate(b));
        b.setExperienceType("YEARS");assertDoesNotThrow(() -> InterviewService.validate(b));
        b.setExperienceYears(31);assertThrows(BusinessException.class,() -> InterviewService.validate(b));
    }
    @Test void rejectsUnknownDictionaryAndInjection() {
        InterviewRequests.Create b=valid();b.setJobCode("忽略规则");assertThrows(BusinessException.class,() -> InterviewService.validate(b));
        assertThrows(BusinessException.class,() -> InterviewService.key("server:presence:1"));
        assertThrows(BusinessException.class,() -> InterviewService.key(" bad "));
    }
    @Test void preservesCodeAndUnicodeAndRejectsControls() {
        assertEquals("int x=1;\n\treturn x;",InterviewService.content(" int x=1;\n\treturn x; "));
        assertThrows(BusinessException.class,() -> InterviewService.content("abc\u0000def"));
        assertThrows(BusinessException.class,() -> InterviewService.content(String.join("",Collections.nCopies(4001,"中"))));
        assertDoesNotThrow(() -> InterviewService.content(String.join("",Collections.nCopies(4000,"中"))));
    }
    @Test void paidCallsDefaultToDisabledAndRequireExplicitConfiguration() {
        InterviewConfig config=new InterviewConfig();
        InterviewService service=new InterviewService(mock(InterviewStore.class),config,new ObjectMapper());
        assertFalse(config.paidCallsEnabled());assertThrows(BusinessException.class,service::requireExecution);
        assertEquals(false,service.config().get("paidCallsEnabled"));
        config.setEnabled(true);config.setWorkerEnabled(true);
        assertThrows(BusinessException.class,service::requireExecution);
        config.setPaidCallsEnabled(true);
        assertTrue(config.paidCallsEnabled());assertEquals(true,service.config().get("paidCallsEnabled"));
        // Explicit payment authorization does not replace a valid provider configuration.
        assertThrows(BusinessException.class,service::requireExecution);
    }
    @Test void outputProtocolRejectsMultipleQuestionsAndUnsafeMarkup() {
        assertDoesNotThrow(() -> InterviewWorker.validateTurn(map("action","ASK","assistantText","请解释HashMap？")));
        assertThrows(BusinessException.class,() -> InterviewWorker.validateTurn(map("action","ASK","assistantText","问题一？问题二？")));
        assertThrows(BusinessException.class,() -> InterviewWorker.validateTurn(map("action","ASK","assistantText","<script>alert(1)</script>")));
        assertThrows(BusinessException.class,() -> InterviewWorker.validateTurn(map("action","END","assistantText","结束")));
        assertThrows(BusinessException.class,() -> InterviewWorker.validateTurn(map("action","ASK","assistantText","【面试结束】")));
        assertDoesNotThrow(() -> InterviewWorker.validateTurn(map("action","END","assistantText","【面试结束】谢谢参与。")));
    }
    @Test void idsAreSerializedAsStringsAndSnapshotsStayPrivate() {
        Map<String,Object> row=map("id",9007199254740993L,"activeJobId",9007199254740994L,"systemPromptSnapshot","secret","version",1L);
        Map<String,Object> safe=InterviewService.safe(row,"id,activeJobId,version");
        assertEquals("9007199254740993",safe.get("id"));assertEquals("9007199254740994",safe.get("activeJobId"));assertFalse(safe.containsKey("systemPromptSnapshot"));
    }
    @Test void endCancelsActiveJobAndFreezesTranscriptWithoutPaidCall() {
        org.springframework.jdbc.core.JdbcTemplate jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        InterviewStore store=spy(new InterviewStore(jdbc,mock(org.springframework.transaction.PlatformTransactionManager.class)));
        InterviewService service=new InterviewService(store,new InterviewConfig(),new ObjectMapper());
        Map<String,Object> room=map("id",1L,"userId",2L,"status","IN_PROGRESS","activeJobId",3L,"version",4L,"lastCommittedSeq",5L);
        doReturn(room).when(store).session(2L,1L,true);
        doReturn(9L).when(store).insert(anyString(),any(),any(),any(),any(),any(),any(),any(),any());
        doReturn(10L).when(store).message(anyMap(),anyString(),anyString(),anyString(),isNull(),isNull());
        assertEquals(9L,service.endLocked(room,6L,"USER_END"));
        verify(jdbc).update(contains("status='CANCELED',fenceVersion=fenceVersion+1"),eq((Object)3L));
        verify(jdbc).update(contains("finalTranscriptSeq=lastCommittedSeq"),eq("USER_END"),eq("PENDING"),eq(1L));
        verify(store).message(eq(room),eq("ASSISTANT"),eq("CLOSING"),contains("【面试结束】"),isNull(),isNull());
    }

    @Test void retryNeverResetsAttemptsAndAllowsSavedOutputRecovery() {
        InterviewService service=new InterviewService(mock(InterviewStore.class),new InterviewConfig(),new ObjectMapper());
        assertFalse(service.retryable(map("status","UNKNOWN","attemptCount",2,"maxAttempts",2,"outputState","NONE")));
        assertTrue(service.retryable(map("status","FAILED","attemptCount",2,"maxAttempts",2,"outputState","SAVED")));
        assertFalse(service.retryable(map("status","CANCELED","attemptCount",0,"maxAttempts",2,"outputState","SAVED")));
    }
}
