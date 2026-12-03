package com.ljx.mianshiya.ai.application;

import com.ljx.mianshiya.ai.core.AiCallException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InterviewReportValidatorTest {
    @Test void explainsInvalidEvidenceWithoutLoggingCandidateContent() {
        Map<String,Object> output=report();
        dimension(output,"dimensions","depth").put("candidateMessageIds",Collections.singletonList("999"));
        InterviewReportValidator.ValidationException error=assertThrows(InterviewReportValidator.ValidationException.class,
                () -> InterviewReportValidator.validate(output,transcript(3)));
        assertEquals("INVALID_REPORT",error.getCode());
        assertEquals("dimensions.depth",error.getField());
        assertEquals("EVIDENCE_ID_NOT_IN_ANSWERS",error.getReason());
    }

    @Test void pollingLogsExcludeOnlyReadsAndHeartbeat() {
        assertTrue(com.ljx.mianshiya.aop.LogInterceptor.isInterviewPolling("GET","/api/ai/interviews/7/jobs/8"));
        assertTrue(com.ljx.mianshiya.aop.LogInterceptor.isInterviewPolling("POST","/api/ai/interviews/7/heartbeat"));
        assertFalse(com.ljx.mianshiya.aop.LogInterceptor.isInterviewPolling("POST","/api/ai/interviews/7/events"));
        assertFalse(com.ljx.mianshiya.aop.LogInterceptor.isInterviewPolling("POST","/api/ai/interviews/7/jobs/8/retry"));
    }

    @Test
    void promptRequestsCompactReportWithoutDroppingEvidenceOrDimensions() {
        String prompt = InterviewReportValidator.systemPrompt();
        assertTrue(prompt.contains("2200 token"));
        assertTrue(prompt.contains("各最多2项"));
        assertTrue(prompt.contains("最多3项"));
        assertTrue(prompt.contains("technicalAccuracy、depth、problemAnalysis、expression、projectPractice"));
        assertTrue(prompt.contains("candidateMessageIds"));
        assertFalse(prompt.contains("每数组最多50项"));
        assertFalse(prompt.contains("1至4000字总评"));
    }

    @Test
    void calculatesWeightedScoreAndNormalizesIdsWithoutTrustingModelTotal() {
        Map<String, Object> output = report();
        output.put("overallScore", 1);
        output.put("sampleSufficient", false);
        Map<String, Object> result = InterviewReportValidator.validate(output, transcript(3));
        assertEquals(new BigDecimal("76.00"), result.get("overallScore"));
        assertEquals(true, result.get("sampleSufficient"));
        assertEquals(Collections.singletonList("101"), dimension(result, "scoreDetails", "technicalAccuracy")
                .get("candidateMessageIds"));
        assertFalse(result.containsKey("dimensions"));
        assertEquals(35, dimension(result, "scoreDetails", "technicalAccuracy").get("weight"));
    }

    @Test
    void insufficientDistinctMainQuestionsCannotProduceOverallScore() {
        List<Map<String, Object>> transcript = transcript(2);
        transcript.add(map("id", 103L, "role", "USER", "messageType", "ANSWER", "questionNo", 2,
                "content", "同一道主问题的追问回答"));
        Map<String, Object> result = InterviewReportValidator.validate(report(), transcript);
        assertNull(result.get("overallScore"));
        assertEquals(false, result.get("sampleSufficient"));
        assertEquals("LOW", result.get("confidence"));
    }

    @Test
    void excludesNullDimensionWeightFromDenominator() {
        Map<String, Object> output = report();
        dimension(output, "dimensions", "technicalAccuracy").putAll(map("score", null,
                "assessment", "证据不足", "questionNo", null, "candidateMessageIds", Collections.emptyList()));
        assertEquals(new BigDecimal("73.85"), InterviewReportValidator.validate(output, transcript(3))
                .get("overallScore"));
    }

    @Test
    void rejectsFabricatedOrNonAnswerEvidence() {
        Map<String, Object> output = report();
        dimension(output, "dimensions", "depth").put("candidateMessageIds", Collections.singletonList("999"));
        assertInvalid(output, transcript(3));
        List<Map<String, Object>> transcript = transcript(3);
        transcript.get(0).put("messageType", "START");
        assertInvalid(report(), transcript);
    }

    @Test
    void rejectsEvidenceWithWrongQuestionNumber() {
        Map<String, Object> output = report();
        dimension(output, "dimensions", "expression").put("questionNo", 2);
        assertInvalid(output, transcript(3));
    }

    @Test
    void rejectsOutOfRangeOrNonNumericScores() {
        for (Object score : Arrays.asList(-1, 101, "80", Double.NaN)) {
            Map<String, Object> output = report();
            dimension(output, "dimensions", "depth").put("score", score);
            assertInvalid(output, transcript(3));
        }
    }

    @Test
    void rejectsExtremeNumericScalePrecisionAndExcessScoreDecimals() {
        for (Object score : Arrays.asList(new BigDecimal("1E-2147483647"),
                new BigDecimal("1E+2147483647"), new BigDecimal("80.123"),
                new BigDecimal("80.000000000000001"), Double.POSITIVE_INFINITY)) {
            Map<String, Object> output = report();
            dimension(output, "dimensions", "depth").put("score", score);
            assertInvalid(output, transcript(3));
        }
        Map<String, Object> output = report();
        dimension(output, "dimensions", "depth").put("score", new BigDecimal("80.25"));
        assertNotNull(InterviewReportValidator.validate(output, transcript(3)).get("overallScore"));
    }

    @Test
    void rejectsFloatingPointIdsButKeepsLargeIntegerIdsExact() {
        for (Object id : Arrays.asList(101.0d, 101.0f, new BigDecimal("101.5"),
                new BigDecimal("1E+2147483647"))) {
            Map<String, Object> output = report();
            dimension(output, "dimensions", "depth").put("candidateMessageIds", Collections.singletonList(id));
            assertInvalid(output, transcript(3));
        }
        List<Map<String, Object>> transcript = transcript(3);
        transcript.get(2).put("id", Long.MAX_VALUE);
        Map<String, Object> output = report();
        dimension(output, "dimensions", "depth").put("candidateMessageIds",
                Collections.singletonList(Long.MAX_VALUE));
        dimension(output, "dimensions", "depth").put("questionNo", 3);
        assertEquals(Collections.singletonList(String.valueOf(Long.MAX_VALUE)),
                dimension(InterviewReportValidator.validate(output, transcript), "scoreDetails", "depth")
                        .get("candidateMessageIds"));
        transcript.get(0).put("id", 101.0d);
        assertInvalid(report(), transcript);
    }

    @Test
    void rejectsFractionalOverflowAndExtremeQuestionNumbers() {
        for (Object questionNo : Arrays.asList(1.5d, Long.MAX_VALUE, new BigDecimal("1E-2147483647"))) {
            Map<String, Object> output = report();
            dimension(output, "dimensions", "depth").put("questionNo", questionNo);
            assertInvalid(output, transcript(3));
        }
    }

    @Test
    void rejectsMissingDimensionsAndTamperedWeights() {
        Map<String, Object> output = report();
        ((Map<?, ?>) output.get("dimensions")).remove("depth");
        assertInvalid(output, transcript(3));
        output = report();
        dimension(output, "dimensions", "depth").put("weight", 99);
        assertInvalid(output, transcript(3));
    }

    @Test
    void rejectsUnboundJudgmentsAndMissingSchemaFields() {
        Map<String, Object> output = report();
        output.put("strengths", Collections.singletonList(map("text", "不错", "questionNo", 1,
                "candidateMessageIds", Collections.emptyList())));
        assertInvalid(output, transcript(3));
        output = report();
        output.remove("schemaVersion");
        assertInvalid(output, transcript(3));
        output = report();
        dimension(output, "dimensions", "depth").remove("score");
        assertInvalid(output, transcript(3));
    }

    @Test
    void emptyTranscriptAllowsOnlyInsufficientEvidenceReport() {
        Map<String, Object> output = report();
        output.put("summary", "证据不足，尚未取得有效回答");
        output.put("evidence", Collections.emptyList());
        for (Object value : ((Map<?, ?>) output.get("dimensions")).values()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> dimension = (Map<String, Object>) value;
            dimension.putAll(map("score", null, "assessment", "证据不足", "questionNo", null,
                    "candidateMessageIds", Collections.emptyList()));
        }
        Map<String, Object> result = InterviewReportValidator.validate(output, Collections.emptyList());
        assertNull(result.get("overallScore"));
        assertEquals("LOW", result.get("confidence"));
    }

    @Test
    void rejectedAndEmptyAnswersDoNotCountAsSufficientSamples() {
        List<Map<String, Object>> transcript = transcript(3);
        transcript.get(2).put("contentStatus", "REJECTED");
        assertNull(InterviewReportValidator.validate(report(), transcript).get("overallScore"));
        transcript = transcript(3);
        transcript.get(2).put("content", "   ");
        assertNull(InterviewReportValidator.validate(report(), transcript).get("overallScore"));
    }

    private static void assertInvalid(Map<String, Object> output, List<Map<String, Object>> transcript) {
        AiCallException exception = assertThrows(AiCallException.class,
                () -> InterviewReportValidator.validate(output, transcript));
        assertEquals("INVALID_REPORT", exception.getCode());
        assertFalse(exception.isRetryable());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> dimension(Map<String, Object> report, String field, String name) {
        return (Map<String, Object>) ((Map<?, ?>) report.get(field)).get(name);
    }

    private static Map<String, Object> report() {
        Map<String, Object> dimensions = new LinkedHashMap<>();
        String[] names = {"technicalAccuracy", "depth", "problemAnalysis", "expression", "projectPractice"};
        int[] scores = {80, 60, 90, 70, 80};
        for (int i = 0; i < names.length; i++) {
            dimensions.put(names[i], map("score", scores[i], "assessment", "回答中有相应表现", "questionNo", 1,
                    "candidateMessageIds", Collections.singletonList(101L)));
        }
        return map("schemaVersion", "interview-report-v1", "summary", "本场练习表现尚可", "sampleSufficient", true,
                "confidence", "HIGH", "dimensions", dimensions, "strengths", Collections.emptyList(),
                "weaknesses", Collections.emptyList(), "improvementPlan", Collections.emptyList(),
                "evidence", Collections.singletonList(map("observation", "回答提到了关键概念", "questionNo", 1,
                        "candidateMessageIds", Collections.singletonList("101"))));
    }

    private static List<Map<String, Object>> transcript(int questions) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 1; i <= questions; i++) {
            result.add(map("id", 100L + i, "role", "USER", "messageType", "ANSWER", "questionNo", i,
                    "contentStatus", "COMMITTED", "content", "候选人技术回答"));
        }
        return result;
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }
}
