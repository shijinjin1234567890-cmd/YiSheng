package com.yisheng.mt;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SentencePiece unigram 分词器（纯 Java 实现，不依赖 native）。
 * 只做 en->zh 这一个模型需要的事：NFKC 归一化、空格换 ▁、Viterbi 切分。
 */
public final class SpmTokenizer {

    private static final char SPACE_MARK = '\u2581';
    private static final float UNK_PENALTY = 10f;

    private static final class Node {
        HashMap<Character, Node> children;
        int id = -1;
        float score;
    }

    private final Node root = new Node();
    private final List<String> pieces = new ArrayList<>();
    private final Map<String, Integer> pieceToId = new HashMap<>();
    private int unkId = 1;
    private float minScore = 0f;

    /** pieces.txt 每行一个 piece，行号就是模型里的 id */
    public SpmTokenizer(File vocabFile) throws IOException {
        loadVocab(vocabFile);
    }

    /** 直接从词表构建（词的 id 用全局 vocab 的 id） */
    private void loadVocab(File vocabFile) throws IOException {
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(vocabFile), StandardCharsets.UTF_8))) {
            String line;
            int id = 0;
            while ((line = r.readLine()) != null) {
                pieces.add(line);
                if (!pieceToId.containsKey(line)) {
                    pieceToId.put(line, id);
                }
                id++;
            }
        }
        Integer u = pieceToId.get("<unk>");
        unkId = u == null ? 1 : u;
    }

    /** src_bpe.txt：piece \t score，只包含源语言词表，用来做切分打分 */
    public void loadScores(File scoreFile) throws IOException {
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(scoreFile), StandardCharsets.UTF_8))) {
            String line;
            boolean first = true;
            while ((line = r.readLine()) != null) {
                int tab = line.lastIndexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String piece = line.substring(0, tab);
                float score;
                try {
                    score = Float.parseFloat(line.substring(tab + 1));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (first) {
                    minScore = score;
                    first = false;
                } else if (score < minScore) {
                    minScore = score;
                }
                Integer id = pieceToId.get(piece);
                if (id == null) {
                    continue;
                }
                insert(piece, id, score);
            }
        }
        if (minScore == 0f) {
            minScore = -20f;
        }
    }

    private void insert(String piece, int id, float score) {
        Node cur = root;
        for (int i = 0; i < piece.length(); i++) {
            char c = piece.charAt(i);
            if (cur.children == null) {
                cur.children = new HashMap<>();
            }
            Node next = cur.children.get(c);
            if (next == null) {
                next = new Node();
                cur.children.put(c, next);
            }
            cur = next;
        }
        cur.id = id;
        cur.score = score;
    }

    /** 文本 -> 全局 vocab id 列表 */
    public int[] encode(String text) {
        String s = normalize(text);
        int n = s.length();
        double[] best = new double[n + 1];
        int[] backAt = new int[n + 1];
        int[] backId = new int[n + 1];
        for (int i = 0; i <= n; i++) {
            best[i] = Double.NEGATIVE_INFINITY;
            backAt[i] = -1;
        }
        best[0] = 0;
        for (int i = 0; i < n; i++) {
            if (best[i] == Double.NEGATIVE_INFINITY) {
                continue;
            }
            Node cur = root;
            for (int j = i; j < n; j++) {
                if (cur.children == null) {
                    break;
                }
                cur = cur.children.get(s.charAt(j));
                if (cur == null) {
                    break;
                }
                if (cur.id >= 0) {
                    double v = best[i] + cur.score;
                    if (v > best[j + 1]) {
                        best[j + 1] = v;
                        backAt[j + 1] = i;
                        backId[j + 1] = cur.id;
                    }
                }
            }
            double uv = best[i] + minScore - UNK_PENALTY;
            if (uv > best[i + 1]) {
                best[i + 1] = uv;
                backAt[i + 1] = i;
                backId[i + 1] = unkId;
            }
        }
        int cnt = 0;
        for (int j = n; j > 0; j = backAt[j]) {
            cnt++;
        }
        int[] ids = new int[cnt];
        int k = cnt - 1;
        for (int j = n; j > 0; j = backAt[j]) {
            ids[k--] = backId[j];
        }
        return ids;
    }

    private String normalize(String text) {
        String t = Normalizer.normalize(text, Normalizer.Form.NFKC);
        t = t.trim().replaceAll("\\s+", " ");
        StringBuilder sb = new StringBuilder(t.length() + 1);
        sb.append(SPACE_MARK);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            sb.append(c == ' ' ? SPACE_MARK : c);
        }
        return sb.toString();
    }

    public String piece(int id) {
        if (id < 0 || id >= pieces.size()) {
            return "";
        }
        return pieces.get(id);
    }

    public List<String> pieces() {
        return pieces;
    }

    /** 把若干 piece 拼成中文：去 ▁、去中日韩字之间的空格 */
    public static String detokenize(List<String> pieces) {
        StringBuilder sb = new StringBuilder();
        for (String p : pieces) {
            sb.append(p);
        }
        String s = sb.toString().replace(SPACE_MARK, ' ').trim();
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' && out.length() > 0) {
                char prev = out.charAt(out.length() - 1);
                if (isCjk(prev)) {
                    continue;
                }
                if (prev == ' ') {
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private static boolean isCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || c == 0x3002 || c == 0xFF0C || c == 0x3001;
    }
}
