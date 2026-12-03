package com.ljx.mianshiya.ai.worker;

import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.ljx.mianshiya.ai.application.InterviewService.map;
import static org.junit.jupiter.api.Assertions.*;

class InterviewWorkerTest {
    @Test void distinguishesValidationFromStorageFailure() {
        RuntimeException invalid=assertThrows(BusinessException.class, () -> InterviewWorker.validateTurn(
                map("action","FOLLOW_UP","assistantText","原理是什么？如何实现？")));
        assertEquals("TURN_MULTIPLE_QUESTIONS",InterviewWorker.failureCode(invalid,"VALIDATE",true,false));
        assertEquals("OUTPUT_SAVE_FAILED",InterviewWorker.failureCode(new IllegalStateException(),"SAVE",true,false));
        assertEquals("RESULT_COMMIT_FAILED",InterviewWorker.failureCode(invalid,"COMMIT",true,true));
    }

    @Test void rejectsMalformedOrTrailingJsonWithoutMisreportingStorageFailure() {
        for(String text:Arrays.asList("前缀```json\n{}\n```","```json\n{} {}\n```","null","[]","{} {}","普通文本")) {
            com.ljx.mianshiya.ai.core.AiCallException error=assertThrows(
                    com.ljx.mianshiya.ai.core.AiCallException.class, () -> InterviewWorker.decodeOutput(text));
            assertEquals("INVALID_OUTPUT_JSON",InterviewWorker.failureCode(error,"VALIDATE",true,false));
        }
        assertDoesNotThrow(() -> InterviewWorker.validateTurn(InterviewWorker.decodeOutput(
                "{\"action\":\"FOLLOW_UP\",\"assistantText\":\"请举一个例子？\"}")));
    }

    @Test void acceptsWholeJsonFenceAndBomWithoutExtractingArbitraryText() {
        for(String text:Arrays.asList("```json\n{\"action\":\"ASK\",\"assistantText\":\"解释原理？\"}\n```", "\uFEFF{\"action\":\"ASK\",\"assistantText\":\"解释原理？\"}"))
            assertDoesNotThrow(() -> InterviewWorker.validateTurn(InterviewWorker.decodeOutput(text)));
        com.ljx.mianshiya.config.InterviewConfig config=new com.ljx.mianshiya.config.InterviewConfig();
        assertEquals(5,config.attemptLimit(2));
        config.setMaxAttempts(8);assertEquals(8,config.attemptLimit(2));
    }

    @Test void acceptsSingleQuestionAndClosingMarkerOnlyForEnd() {
        for (String action : Arrays.asList("ASK", "FOLLOW_UP", "CLARIFY"))
            assertDoesNotThrow(() -> InterviewWorker.validateTurn(map("action", action, "assistantText", "请解释集合的用途？")));
        assertDoesNotThrow(() -> InterviewWorker.validateTurn(map("action", "END", "assistantText", "【面试结束】感谢参与。")));
    }

    @Test void rejectsUnknownActionMissingTextAndMultipleQuestions() {
        for (Map<String,Object> output : Arrays.asList(
                map("action", "UNKNOWN", "assistantText", "内容"),
                map("action", "ASK"), map("action", "ASK", "assistantText", 123),
                map("action", "ASK", "assistantText", "  \n\t "),
                map("action", "ASK", "assistantText", "集合是什么？如何使用?"),
                map("action", "ASK", "assistantText", "【面试结束】"),
                map("action", "END", "assistantText", "感谢参与")))
            assertThrows(BusinessException.class, () -> InterviewWorker.validateTurn(output));
    }

    @Test void rejectsHtmlUnsafeSchemesAndOversizedAssistantText() {
        for (String text : Arrays.asList("<script>alert(1)</script>", "<img src=x>", "[链接](JaVaScRiPt:alert(1))",
                "[链接](DATA:text/html,内容)", String.join("", Collections.nCopies(12001, "a"))))
            assertThrows(BusinessException.class, () -> InterviewWorker.validateTurn(map("action", "ASK", "assistantText", text)));
        assertDoesNotThrow(() -> InterviewWorker.validateTurn(map("action", "ASK", "assistantText", String.join("", Collections.nCopies(12000, "a")))));
    }
}
