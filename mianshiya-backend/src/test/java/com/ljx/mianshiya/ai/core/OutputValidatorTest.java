package com.ljx.mianshiya.ai.core;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class OutputValidatorTest {
    private final OutputValidator validator = new OutputValidator();

    @Test void preservesTechnicalSyntax() {
        assertEquals(Arrays.asList("List<String>的作用？", "C++引用是什么？"), validator.questions("1. List<String>的作用？\r\n2. C++引用是什么？", 2));
    }

    @Test void rejectsInvalidNumberingExtraTextAndDuplicates() {
        for (String output : Arrays.asList("题目如下\n1. Java？", "2. Java？", "1. Java？\n2. Java？", "1. Java？\n答案：解释", "1. <script>alert(1)</script>", "1. Java\u0000？")) {
            assertThrows(AiCallException.class, () -> validator.questions(output, 1));
        }
        assertThrows(AiCallException.class, () -> validator.questions("1. Java？", 2));
        assertThrows(AiCallException.class, () -> validator.questions("1. Java？\n2. Java？", 2));
    }

    @Test void preservesAnswerCodeButRejectsUnsafeOrIncompleteMarkdown() {
        String answer = "## 核心结论\n泛型保证类型安全。\n\n## 详细解析\n```java\nList<String> items;\n```";
        assertEquals(answer, validator.answer(answer));
        assertEquals(answer + "\ncontent = 1; condition = true;", validator.answer(answer + "\ncontent = 1; condition = true;"));
        assertThrows(AiCallException.class, () -> validator.answer("## 核心结论\n## 详细解析\n说明"));
        assertThrows(AiCallException.class, () -> validator.answer("## 核心结论\n答案"));
        assertThrows(AiCallException.class, () -> validator.answer(answer + "\n<script>alert(1)</script>"));
        assertThrows(AiCallException.class, () -> validator.answer(answer + "\n[链接](javascript:alert(1))"));
        assertThrows(AiCallException.class, () -> validator.answer(answer + "\n```"));
        for (String html : Arrays.asList("<object>内容</object>", "<a href='https://example.com'>链接</a>", "<div>内容</div>", "<custom onclick='alert(1)'>")) {
            assertThrows(AiCallException.class, () -> validator.answer(answer + "\n" + html));
        }
    }

    @Test void answerUsesPublishableUtf8ByteLimit() {
        String prefix = "## 核心结论\n结论\n\n## 详细解析\n";
        int remaining = 60000 - prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        char[] fill = new char[remaining];
        java.util.Arrays.fill(fill, 'a');
        String answer = prefix + new String(fill);
        assertEquals(answer, validator.answer(answer));
        assertThrows(AiCallException.class, () -> validator.answer(answer + "中"));
    }

    @Test void fingerprintsNormalizeWhitespaceNotTechnicalSymbolsOrCase() {
        assertEquals(OutputValidator.fingerprint(" Java  问题 "), OutputValidator.fingerprint("Java 问题"));
        assertNotEquals(OutputValidator.fingerprint("C++"), OutputValidator.fingerprint("C"));
        assertNotEquals(OutputValidator.fingerprint("Java"), OutputValidator.fingerprint("java"));
    }
}
