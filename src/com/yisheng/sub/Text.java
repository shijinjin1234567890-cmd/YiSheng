package com.yisheng.sub;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 纯 Java 的文本处理：不碰任何 Android API，所以 PC 上的模拟器能直接用同一份代码。
 * App 里 SubtitleService 的那几个同名方法只是转发到这里，保证「模拟跑通」等于「手机上一致」。
 */
final class Text {

    private Text() {
    }

    /** 开头这些词，说明这一条是在接上一句的话 */
    private static final Set<String> CONTINUATION = new HashSet<String>(Arrays.asList(
            "of", "to", "in", "on", "at", "for", "with", "by", "from", "about",
            "than", "as", "into", "over", "under", "during", "through", "between",
            "after", "before", "without", "within", "across", "along", "against",
            "toward", "that", "which", "who", "whose", "whom", "because", "if",
            "while", "unless", "although", "though", "or", "nor", "and", "but",
            "so", "then", "not", "very", "only", "also", "just", "even", "still",
            "all", "any", "some", "every", "each", "both", "another", "one", "two"));

    /** 这句话的开头是不是「接着上一句说的」 */
    static boolean startsContinuation(String text) {
        String t = text == null ? "" : text.trim().toLowerCase();
        if (t.isEmpty()) {
            return false;
        }
        int i = 0;
        while (i < t.length() && !Character.isLetter(t.charAt(i))) {
            i++;
        }
        int j = i;
        while (j < t.length() && Character.isLetter(t.charAt(j))) {
            j++;
        }
        if (j <= i) {
            return false;
        }
        return CONTINUATION.contains(t.substring(i, j));
    }

    /** 补大写、补句号：翻译模型是按「正常句子」训练的，这样比裸词串准 */
    static String forMt(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) {
            return t;
        }
        // 口吃/重复折叠：把 "my my my"、"didn't didn't"、"it was it was" 压成一次，
        // 否则翻译模型会被带偏，输出「我不知道。我不知道。我不知道。」
        t = dedup(t);
        // 识别器输出全小写，翻译模型却区分大小写：先把专名的大写还回去
        t = NounFix.apply(t);
        char c = t.charAt(0);
        if (c >= 'a' && c <= 'z') {
            t = Character.toUpperCase(c) + t.substring(1);
        }
        char last = t.charAt(t.length() - 1);
        if (last != '.' && last != '?' && last != '!') {
            t = t + ".";
        }
        return t;
    }

    static int wordCount(String s) {
        int n = 0;
        boolean in = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n') {
                in = false;
            } else if (!in) {
                in = true;
                n++;
            }
        }
        return n;
    }

    static String stripTail(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith(".") || t.endsWith(",") || t.endsWith("?")) {
            t = t.substring(0, t.length() - 1).trim();
        }
        return t;
    }

    /** 合法的重复：不是口吃，是真语法（"that that"、过去完成 "had had"） */
    private static final Set<String> LEGIT_DOUBLE = new HashSet<String>(Arrays.asList(
            "that", "had", "have", "do", "did"));

    /**
     * 口吃/重复折叠：把连续重复的词或两词短语压成一次。
     *   "my my my"      → "my"
     *   "i didn't didn't know" → "i didn't know"
     *   "it was it was" → "it was"
     * 注意别把 "that that"（That that is true）、"had had"（过去完成）压掉。
     */
    static String dedup(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String t = s.replaceAll("\\s+", " ").trim();
        String[] w = t.split(" ");
        if (w.length < 2) {
            return t;
        }
        java.util.List<String> a = new java.util.ArrayList<String>();
        for (int i = 0; i < w.length; i++) {
            if (!a.isEmpty() && sameWord(a.get(a.size() - 1), w[i])
                    && !LEGIT_DOUBLE.contains(key(w[i]))) {
                continue;
            }
            a.add(w[i]);
        }
        // 两词短语重复："it was it was" → "it was"
        java.util.List<String> b = new java.util.ArrayList<String>();
        for (int i = 0; i < a.size(); i++) {
            if (i + 3 < a.size()
                    && sameWord(a.get(i), a.get(i + 2))
                    && sameWord(a.get(i + 1), a.get(i + 3))
                    && !LEGIT_DOUBLE.contains(key(a.get(i)))
                    && !LEGIT_DOUBLE.contains(key(a.get(i + 1)))) {
                b.add(a.get(i));
                b.add(a.get(i + 1));
                i += 3;
            } else {
                b.add(a.get(i));
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(b.get(i));
        }
        return sb.toString();
    }

    private static boolean sameWord(String x, String y) {
        return key(x).equals(key(y));
    }

    private static String key(String s) {
        int i = 0;
        int j = s.length();
        while (i < j && !Character.isLetterOrDigit(s.charAt(i))) {
            i++;
        }
        while (j > i && !Character.isLetterOrDigit(s.charAt(j - 1))) {
            j--;
        }
        return s.substring(i, j).toLowerCase();
    }
}
