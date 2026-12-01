package com.yisheng.mt;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * 手机本地英译中：Marian(opus-mt-en-zh) 的 ONNX int8 版本 + 自写分词器。
 * 纯 Java，不依赖 Android，方便在电脑上用同一份代码验证。
 */
public final class Translator {

    private static final int PAD = 65000;
    private static final int EOS = 0;
    private static final int UNK = 1;
    private static final int BOS = 65000;
    private static final int MAX_SOURCE_TOKENS = 96;
    // 只处理整条都是相同短句的输出。有标点时两遍算重复，无标点时至少三遍。
    private static final Pattern REPEATED_SENTENCE =
            Pattern.compile("^([\\p{IsHan}]{2,16}[。！？!?])(?:\\s*\\1)+$");
    private static final Pattern REPEATED_PHRASE =
            Pattern.compile("^([\\p{IsHan}]{2,12}?)\\1{2,}([。！？!?]?)$");

    private final OrtEnvironment env;
    private final OrtSession enc;
    private final OrtSession dec;
    private final SpmTokenizer tok;
    private final int beamSize;
    private final int maxTokens;
    private volatile boolean closed;

    public Translator(File dir, int threads, int beamSize) throws Exception {
        this.beamSize = Math.max(1, beamSize);
        this.maxTokens = 48;
        this.tok = new SpmTokenizer(new File(dir, "vocab.txt"));
        tok.loadScores(new File(dir, "src_bpe.txt"));
        this.env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        try {
            opts.setIntraOpNumThreads(Math.max(1, threads));
            opts.setInterOpNumThreads(1);
        } catch (Throwable ignored) {
        }
        this.enc = env.createSession(new File(dir, "encoder.onnx").getAbsolutePath(), opts);
        this.dec = env.createSession(new File(dir, "decoder.onnx").getAbsolutePath(), opts);
    }

    public synchronized String translate(String text) {
        if (closed || text == null) {
            return null;
        }
        String src = text.trim();
        if (src.isEmpty()) {
            return "";
        }
        // 新闻、口播里的套话会反复出现（"thanks for joining us"），命中就别再算一遍
        String hit = cache.get(src);
        if (hit != null) {
            return hit;
        }
        int[] ids = tok.encode(src);
        if (ids.length == 0) {
            return "";
        }
        String out = ids.length <= MAX_SOURCE_TOKENS ? translateTokens(ids) : translateLong(ids);
        if (out == null || out.isEmpty()) return null;
        out = cleanRepetition(src, out);
        cache.put(src, out);
        return out;
    }

    private String translateLong(int[] ids) {
        StringBuilder translated = new StringBuilder();
        for (int start = 0; start < ids.length;) {
            // 每段给 48 步解码留出余量，优先在完整句末切开。
            int limit = Math.min(start + maxTokens, ids.length);
            int end = limit;
            for (int i = start + 1; i <= limit; i++) {
                if (i < ids.length && !tok.piece(ids[i]).startsWith("▁")) continue;
                end = i;
                String last = tok.piece(ids[i - 1]);
                if (last.equals(".") || last.equals("!") || last.equals("?")) break;
            }
            String part = translateTokens(java.util.Arrays.copyOfRange(ids, start, end));
            if (part == null || part.isEmpty()) return null;
            translated.append(part);
            if (end < ids.length) {
                String last = tok.piece(ids[end - 1]);
                char tail = part.charAt(part.length() - 1);
                if (Character.isLetterOrDigit(tail)) {
                    if (last.equals(".")) translated.append('。');
                    else if (last.equals("?")) translated.append('？');
                    else if (last.equals("!")) translated.append('！');
                    else translated.append(' ');
                }
            }
            start = end;
        }
        return translated.toString();
    }

    static String cleanRepetition(String source, String zh) {
        Matcher sentence = REPEATED_SENTENCE.matcher(zh);
        Matcher phrase = REPEATED_PHRASE.matcher(zh);
        boolean punctuated = sentence.matches();
        if (!punctuated && !phrase.matches()) return zh;
        // 单个简短英文短语才消重。含并列、标点、多句或重复单词时保留原译。
        String words = source.toLowerCase(Locale.ROOT).replaceFirst("[.!?]$", "");
        if (!words.matches("[a-z']+( [a-z']+){0,4}")) return zh;
        Set<String> seen = new HashSet<>();
        for (String word : words.split(" ")) {
            if (!seen.add(word) || word.equals("and") || word.equals("or")) return zh;
        }
        return punctuated ? sentence.group(1) : phrase.group(1) + phrase.group(2);
    }

    private String translateTokens(int[] ids) {
        float[][][] hidden;
        long srcLen = ids.length + 1L;   // 末尾补 </s>
        try {
            long[] in = new long[ids.length + 1];
            for (int i = 0; i < ids.length; i++) {
                in[i] = ids[i];
            }
            in[ids.length] = EOS;
            long[] shape = new long[]{1, srcLen};
            long[] mask = new long[(int) srcLen];
            java.util.Arrays.fill(mask, 1L);

            Map<String, OnnxTensor> feeds = new HashMap<>();
            OnnxTensor tIn = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(in), shape);
            OnnxTensor tMask = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(mask), shape);
            feeds.put("input_ids", tIn);
            feeds.put("attention_mask", tMask);
            OrtSession.Result r = enc.run(feeds);
            hidden = (float[][][]) r.get(0).getValue();
            tIn.close();
            tMask.close();
            r.close();
        } catch (Throwable t) {
            return null;
        }
        return decode(hidden, (int) srcLen);
    }

    private final Map<String, String> cache = new java.util.LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 96;
        }
    };

    private String decode(float[][][] hidden, int srcLen) {
        int b = beamSize;
        // 所有 beam 共用同一份 encoder 输出
        float[][][] hb = new float[b][srcLen][512];
        for (int i = 0; i < b; i++) {
            hb[i] = hidden[0];
        }
        long[][] maskRows = new long[b][srcLen];
        for (long[] row : maskRows) {
            java.util.Arrays.fill(row, 1L);
        }

        List<int[]> beams = new ArrayList<>();
        List<Double> beamScore = new ArrayList<>();
        beams.add(new int[]{BOS});
        beamScore.add(0.0);
        List<int[]> fin = new ArrayList<>();
        List<Double> finScore = new ArrayList<>();

        try {
            for (int step = 0; step < maxTokens; step++) {
                if (beams.isEmpty()) {
                    break;
                }
                int nb = beams.size();
                int sl = beams.get(0).length;
                long[][] idsArr = new long[nb][];
                for (int i = 0; i < nb; i++) {
                    idsArr[i] = new long[sl];
                    int[] src = beams.get(i);
                    for (int j = 0; j < sl; j++) {
                        idsArr[i][j] = src[j];
                    }
                }
                float[][][] hs = new float[nb][][];
                long[][] mrows = new long[nb][];
                for (int i = 0; i < nb; i++) {
                    hs[i] = hb[i];
                    mrows[i] = maskRows[i];
                }

                float[][] logits;
                try (OnnxTensor tIds = OnnxTensor.createTensor(env,
                        java.nio.LongBuffer.wrap(flatten(idsArr)), new long[]{nb, sl});
                     OnnxTensor tMask = OnnxTensor.createTensor(env,
                             java.nio.LongBuffer.wrap(flatten(mrows)), new long[]{nb, srcLen});
                     OnnxTensor tH = OnnxTensor.createTensor(env, hs)) {
                    Map<String, OnnxTensor> feeds = new HashMap<>();
                    feeds.put("input_ids", tIds);
                    feeds.put("encoder_attention_mask", tMask);
                    feeds.put("encoder_hidden_states", tH);
                    OrtSession.Result r = dec.run(feeds);
                    float[][][] out = (float[][][]) r.get(0).getValue();
                    logits = new float[nb][];
                    for (int i = 0; i < nb; i++) {
                        logits[i] = out[i][sl - 1];
                    }
                    r.close();
                }

                List<int[]> candSeq = new ArrayList<>();
                List<Double> candScore = new ArrayList<>();
                for (int i = 0; i < nb; i++) {
                    float[] lg = logits[i];
                    lg[PAD] = -1e9f;
                    lg[UNK] = -1e9f;
                    double max = Double.NEGATIVE_INFINITY;
                    for (float v : lg) {
                        if (v > max) {
                            max = v;
                        }
                    }
                    double sum = 0;
                    for (float v : lg) {
                        sum += Math.exp(v - max);
                    }
                    double logZ = max + Math.log(sum);
                    int[] top = topK(lg, logZ, beamSize);
                    int[] base = beams.get(i);
                    double bs = beamScore.get(i);
                    for (int t : top) {
                        int[] ns = java.util.Arrays.copyOf(base, base.length + 1);
                        ns[base.length] = t;
                        candSeq.add(ns);
                        candScore.add(bs + (lg[t] - logZ));
                    }
                }

                Integer[] order = new Integer[candSeq.size()];
                for (int i = 0; i < order.length; i++) {
                    order[i] = i;
                }
                final List<int[]> cs = candSeq;
                final List<Double> csc = candScore;
                java.util.Arrays.sort(order, new java.util.Comparator<Integer>() {
                    @Override
                    public int compare(Integer x, Integer y) {
                        return Double.compare(norm(csc.get(y), cs.get(y).length),
                                norm(csc.get(x), cs.get(x).length));
                    }
                });

                beams = new ArrayList<>();
                beamScore = new ArrayList<>();
                for (int idx : order) {
                    int[] seq = cs.get(idx);
                    double sc = csc.get(idx);
                    if (seq[seq.length - 1] == EOS) {
                        fin.add(seq);
                        finScore.add(sc);
                    } else if (beams.size() < beamSize) {
                        beams.add(seq);
                        beamScore.add(sc);
                    }
                    if (fin.size() >= beamSize) {
                        break;
                    }
                }
                if (fin.size() >= beamSize) {
                    break;
                }
            }
        } catch (Throwable t) {
            if (beams.isEmpty()) {
                return null;
            }
        }

        int[] bestSeq;
        if (!fin.isEmpty()) {
            int bi = 0;
            double bs = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < fin.size(); i++) {
                double v = norm(finScore.get(i), fin.get(i).length);
                if (v > bs) {
                    bs = v;
                    bi = i;
                }
            }
            bestSeq = fin.get(bi);
        } else if (!beams.isEmpty()) {
            int bi = 0;
            double bs = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < beams.size(); i++) {
                double v = norm(beamScore.get(i), beams.get(i).length);
                if (v > bs) {
                    bs = v;
                    bi = i;
                }
            }
            bestSeq = beams.get(bi);
        } else {
            return null;
        }

        List<String> outPieces = new ArrayList<>();
        for (int i = 1; i < bestSeq.length; i++) {
            int id = bestSeq[i];
            if (id == EOS) {
                break;
            }
            String p = tok.piece(id);
            if (!p.isEmpty()) {
                outPieces.add(p);
            }
        }
        List<String> dedup = collapse(outPieces);
        String zh = SpmTokenizer.detokenize(dedup);
        return zh.isEmpty() ? null : zh;
    }

    /** 贪心解码偶尔会把同一个字连吐好几遍，这里压掉 */
    private static List<String> collapse(List<String> in) {
        List<String> out = new ArrayList<>(in.size());
        int i = 0;
        while (i < in.size()) {
            int j = i + 1;
            while (j < in.size() && in.get(j).equals(in.get(i))) {
                j++;
            }
            out.add(in.get(i));
            if (j - i >= 3) {
                // 连续 3 个以上重复，只保留一个
                i = j;
            } else {
                for (int k = i + 1; k < j; k++) {
                    out.add(in.get(k));
                }
                i = j;
            }
        }
        return out;
    }

    private static double norm(double score, int len) {
        return score / Math.pow((5.0 + len) / 6.0, 0.6);
    }

    private static long[] flatten(long[][] a) {
        int n = 0;
        for (long[] r : a) {
            n += r.length;
        }
        long[] out = new long[n];
        int k = 0;
        for (long[] r : a) {
            for (long v : r) {
                out[k++] = v;
            }
        }
        return out;
    }

    private static int[] topK(float[] lg, double logZ, int k) {
        int[] idx = new int[k];
        float[] val = new float[k];
        java.util.Arrays.fill(val, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < lg.length; i++) {
            float v = lg[i];
            if (v <= val[k - 1]) {
                continue;
            }
            int pos = k - 1;
            while (pos > 0 && val[pos - 1] < v) {
                val[pos] = val[pos - 1];
                idx[pos] = idx[pos - 1];
                pos--;
            }
            val[pos] = v;
            idx[pos] = i;
        }
        return idx;
    }

    public synchronized void close() {
        closed = true;
        try {
            enc.close();
        } catch (Throwable ignored) {
        }
        try {
            dec.close();
        } catch (Throwable ignored) {
        }
    }
}
