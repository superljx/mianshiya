package com.ljx.mianshiya.ai.core;

import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

@Component
public class OutputValidator {
    private static final Pattern LINE = Pattern.compile("([1-9][0-9]*)\\. (.+)");
    private static final Pattern DANGER = Pattern.compile("(?is)<\\s*/?\\s*(?:script|iframe|object|embed|svg|math|style|a|img)(?:\\s|>|/)|(?<![\\p{L}\\p{N}_])<\\s*/?\\s*(?:a|abbr|address|area|article|aside|audio|b|base|bdi|bdo|blockquote|body|br|button|canvas|caption|cite|code|col|colgroup|data|datalist|dd|del|details|dfn|dialog|div|dl|dt|em|embed|fieldset|figcaption|figure|footer|form|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|kbd|label|legend|li|link|main|map|mark|menu|meta|meter|nav|noscript|object|ol|optgroup|option|output|p|picture|pre|progress|q|rp|rt|ruby|s|samp|script|section|select|slot|small|source|span|strong|style|sub|summary|sup|svg|math|table|tbody|td|template|textarea|tfoot|th|thead|time|title|tr|track|u|ul|var|video|wbr)(?:\\s|>|/)|<[^>]*[\\s/][a-z][a-z0-9:-]*\\s*=|<!--|<!DOCTYPE|(?:javascript|vbscript|data)\\s*:");

    public List<String> questions(String text, int expectedCount) {
        if (expectedCount < 1 || expectedCount > 50) throw invalid();
        String normalized = normalize(text);
        if (normalized.getBytes(StandardCharsets.UTF_8).length > 65536) throw invalid();
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : normalized.split("\\n")) {
            if (line.trim().isEmpty()) continue;
            Matcher matcher = LINE.matcher(line.trim());
            if (!matcher.matches() || !matcher.group(1).equals(String.valueOf(result.size() + 1))) throw invalid();
            String title = matcher.group(2).trim().replaceAll("[\\p{Zs}\\t]+", " ");
            if (title.isEmpty() || title.length() > 256 || title.contains("```") || title.matches("(?s).*答案\\s*[：:].*") || DANGER.matcher(title).find() || !seen.add(fingerprint(title))) throw invalid();
            result.add(title);
        }
        if (result.size() != expectedCount) throw invalid();
        return result;
    }

    public String answer(String text) {
        String normalized = normalize(text).trim();
        int detail = normalized.indexOf("\n## 详细解析\n");
        if (normalized.getBytes(StandardCharsets.UTF_8).length > 60000 || !normalized.startsWith("## 核心结论\n") || detail < "## 核心结论\n".length()
                || normalized.substring("## 核心结论\n".length(), detail).trim().isEmpty()
                || normalized.substring(detail + "\n## 详细解析\n".length()).trim().isEmpty()
                || DANGER.matcher(normalized).find()) throw invalid();
        long fences = Arrays.stream(normalized.split("\n")).filter(s -> s.trim().startsWith("```")).count();
        if (fences % 2 != 0) throw invalid();
        return normalized;
    }

    public static String fingerprint(String text) {
        String canonical = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFC).trim().replaceAll("[\\p{Z}\\s]+", " ");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format("%02x", b & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String normalize(String text) {
        if (text == null || text.trim().isEmpty()) throw invalid();
        String value = Normalizer.normalize(text.replace("\r\n", "\n"), Normalizer.Form.NFC);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((Character.isISOControl(c) && c != '\n' && c != '\t') || Character.getType(c) == Character.FORMAT) throw invalid();
        }
        return value;
    }

    private static AiCallException invalid() { return new AiCallException("INVALID_OUTPUT", true, null); }
}
