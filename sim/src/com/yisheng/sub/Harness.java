package com.yisheng.sub;

import com.yisheng.mt.Translator;

import java.io.File;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PC 端回归模拟器。
 *
 * 它跑的是 App 里同一份代码：SentenceSplitter（断句）、NounFix（专名）、
 * Text.forMt / stripTail / wordCount，以及同一套 ONNX 翻译模型。
 * 只有「音频→碎片」这一步是语料直接给的——那是 Vosk 的活儿，PC 上跑不动。
 *
 * 用法：java -cp ... com.yisheng.sub.Harness <mt模型目录> <输出json>
 */
public final class Harness {

    static final class Row {
        int id;
        int emitAt;
        int mtCost;
        int latency;
        String en;
        String zh = "";
        boolean complete;
        boolean structural;
        boolean merged;
        final List<String> flags = new ArrayList<String>();

        int wc() {
            return wordCount(en);
        }
    }

    static final class Result {
        Corpus.Case c;
        final List<Row> rows = new ArrayList<Row>();
        final List<Row> naive = new ArrayList<Row>();
        int maxBacklog;
        int totalMt;
    }

    private static Translator MT;
    private static long mClock;
    private static int mNow;

    // 与 SubtitleService 一致的合并状态
    private static long mOpenId;
    private static String mOpenText;
    private static int mOpenAt;
    private static long mLastId;
    private static String mLastText;
    private static int mLastAt;

    private static final int OPEN_MS = 6000;
    private static final int MERGE_MS = 5200;
    private static final int MERGE_MAX_WORDS = 7;
    private static final int MERGE_CAP = 24;

    // 翻译队列时钟
    private static long mMtClock;
    private static int mMaxBacklog;
    private static int mTotalMt;

    private static final List<Row> mRows = new ArrayList<Row>();

    public static void main(String[] args) throws Exception {
        long t0 = System.currentTimeMillis();
        File mtDir = new File(args[0]);
        File out = new File(args[1]);
        MT = new Translator(mtDir, 4, 2);

        Corpus.Case[] all = Corpus.all();
        List<Result> results = new ArrayList<Result>();
        for (int i = 0; i < all.length; i++) {
            results.add(run(all[i]));
            System.out.println("done " + (i + 1) + "/" + all.length + " " + all[i].name);
        }

        // 汇总
        int cFrag = 0, cSent = 0, cHalf = 0, cTiny = 0, cLong = 0;
        int cRepeat = 0, cEnLeft = 0, cShortZh = 0, cRatio = 0, cHold = 0;
        int cNaive = 0, cNaiveHalf = 0, cAllTrans = 0, cBacklog = 0;
        for (int i = 0; i < results.size(); i++) {
            Result r = results.get(i);
            cFrag += r.c.frags.length;
            cSent += r.rows.size();
            cNaive += r.naive.size();
            cAllTrans += r.rows.size() + r.naive.size();
            cBacklog += r.maxBacklog;
            for (int k = 0; k < r.naive.size(); k++) {
                if (!SentenceSplitter.isComplete(r.naive.get(k).en)) {
                    cNaiveHalf++;
                }
            }
            for (int k = 0; k < r.rows.size(); k++) {
                Row w = r.rows.get(k);
                for (int j = 0; j < w.flags.size(); j++) {
                    String f = w.flags.get(j);
                    if (f.equals("HALF")) cHalf++;
                    else if (f.equals("TINY")) cTiny++;
                    else if (f.equals("LONG")) cLong++;
                    else if (f.equals("REPEAT")) cRepeat++;
                    else if (f.equals("ENLEFT")) cEnLeft++;
                    else if (f.equals("SHORTZH")) cShortZh++;
                    else if (f.equals("RATIO")) cRatio++;
                    else if (f.equals("HOLD")) cHold++;
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("========== 汇总 ==========\n");
        sb.append("场景 ").append(results.size()).append(" 个\n");
        sb.append("识别片段 ").append(cFrag).append(" 段\n");
        sb.append("旧版直译会出 ").append(cNaive).append(" 条字幕，其中 ")
                .append(cNaiveHalf).append(" 条是不完整的半句\n");
        sb.append("现在出 ").append(cSent).append(" 条字幕\n");
        sb.append("  半句送翻(HALF)   ").append(cHalf).append("\n");
        sb.append("  碎片<3词(TINY)   ").append(cTiny).append("\n");
        sb.append("  >24词(LONG)      ").append(cLong).append("\n");
        sb.append("  译文复读(REPEAT) ").append(cRepeat).append("\n");
        sb.append("  残留英文(ENLEFT) ").append(cEnLeft).append("\n");
        sb.append("  译文过短(SHORTZH)").append(cShortZh).append("\n");
        sb.append("  长度失真(RATIO)  ").append(cRatio).append("\n");
        sb.append("  压太久(HOLD)     ").append(cHold).append("\n");
        sb.append("队列最大积压 ").append(cBacklog).append(" 条\n");
        sb.append("翻译调用 ").append(cAllTrans).append(" 次\n");
        sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000.0).append(" s\n");
        System.out.println(sb);

        PrintWriter w = new PrintWriter(new OutputStreamWriter(new FileOutputStream(out), "UTF-8"));
        w.println("{");
        w.print("\"summary\":{");
        w.print("\"cases\":" + results.size());
        w.print(",\"frags\":" + cFrag);
        w.print(",\"naive\":" + cNaive);
        w.print(",\"naiveHalf\":" + cNaiveHalf);
        w.print(",\"sent\":" + cSent);
        w.print(",\"half\":" + cHalf);
        w.print(",\"tiny\":" + cTiny);
        w.print(",\"long\":" + cLong);
        w.print(",\"repeat\":" + cRepeat);
        w.print(",\"enleft\":" + cEnLeft);
        w.print(",\"shortzh\":" + cShortZh);
        w.print(",\"ratio\":" + cRatio);
        w.print(",\"hold\":" + cHold);
        w.print(",\"trans\":" + cAllTrans);
        w.println("},");
        w.print("\"cases\":[");
        for (int i = 0; i < results.size(); i++) {
            Result r = results.get(i);
            if (i > 0) w.print(",");
            w.println();
            w.print("{\"name\":\"" + esc(r.c.name) + "\",\"kind\":\"" + esc(r.c.kind) + "\"");
            w.print(",\"frags\":" + r.c.frags.length + ",\"backlog\":" + r.maxBacklog);
            w.print(",\"naive\":[");
            for (int k = 0; k < r.naive.size(); k++) {
                if (k > 0) w.print(",");
                w.print("{\"en\":\"" + esc(r.naive.get(k).en) + "\",\"zh\":\"" + esc(r.naive.get(k).zh) + "\"}");
            }
            w.print("],\"rows\":[");
            for (int k = 0; k < r.rows.size(); k++) {
                Row x = r.rows.get(k);
                if (k > 0) w.print(",");
                w.print("{\"en\":\"" + esc(x.en) + "\",\"zh\":\"" + esc(x.zh) + "\"");
                w.print(",\"wc\":" + x.wc() + ",\"mt\":" + x.mtCost + ",\"lat\":" + x.latency);
                w.print(",\"complete\":" + x.complete + ",\"merged\":" + x.merged);
                w.print(",\"flags\":[");
                for (int j = 0; j < x.flags.size(); j++) {
                    if (j > 0) w.print(",");
                    w.print("\"" + x.flags.get(j) + "\"");
                }
                w.print("]}");
            }
            w.print("]}");
        }
        w.println();
        w.println("]}");
        w.close();
        MT.close();
    }

    private static Result run(Corpus.Case cs) {
        Result r = new Result();
        r.c = cs;

        // ---- 旧行为：每个识别片段直接当一句 ----
        for (int i = 0; i < cs.frags.length; i++) {
            Row n = new Row();
            n.en = Text.forMt(cs.frags[i]);
            n.zh = safeTranslate(n.en);
            r.naive.add(n);
        }

        // ---- 现在的行为 ----
        mRows.clear();
        mNow = 0;
        mOpenId = 0;
        mOpenText = null;
        mOpenAt = 0;
        mLastId = 0;
        mLastText = null;
        mLastAt = 0;
        mMtClock = 0;
        mMaxBacklog = 0;
        mTotalMt = 0;

        SentenceSplitter sp = new SentenceSplitter();
        for (int i = 0; i < cs.frags.length; i++) {
            int words = wordCount(cs.frags[i]);
            mNow += Math.max(650, words * 330);
            sp.push(cs.frags[i]);
            String s;
            while ((s = sp.pollReady()) != null) {
                commit(s, true);
            }
            int gap = cs.gaps[Math.min(i, cs.gaps.length - 1)];
            int q = 0;
            while (q < gap) {
                q += 50;
                mNow += 50;
                if (q >= 1500) {
                    String t = sp.takeRest(q);
                    if (t != null) {
                        commit(t, false);
                    }
                    break;
                }
            }
        }
        String rest = sp.takeRest(99999);
        if (rest != null) {
            commit(rest, false);
        }

        r.rows.addAll(mRows);
        r.maxBacklog = mMaxBacklog;
        r.totalMt = mTotalMt;
        return r;
    }

    /** 与 SubtitleService.commitSentence 同一套决策 */
    private static void commit(String raw, boolean structural) {
        final String text = Text.forMt(raw);
        if (text.isEmpty()) {
            return;
        }
        long target = 0;
        String base = null;
        if (!structural) {
            if (mOpenId != 0 && mOpenText != null && mNow - mOpenAt < OPEN_MS) {
                target = mOpenId;
                base = mOpenText;
            } else if (mLastId != 0 && mLastText != null && mNow - mLastAt <= MERGE_MS
                    && wordCount(text) <= MERGE_MAX_WORDS
                    && wordCount(mLastText) + wordCount(text) <= MERGE_CAP
                    && Text.startsContinuation(text)) {
                target = mLastId;
                base = mLastText;
            }
        }
        if (target != 0) {
            String merged = Text.stripTail(base) + " " + text;
            if (wordCount(merged) <= 32) {
                Row open = find(target);
                if (open != null) {
                    open.en = merged;
                    open.zh = "···";
                    open.merged = true;
                    open.flags.clear();
                    translate(open);
                }
                mLastId = target;
                mLastText = merged;
                mLastAt = mNow;
                if (SentenceSplitter.isComplete(merged)) {
                    mOpenId = 0;
                    mOpenText = null;
                } else {
                    mOpenId = target;
                    mOpenText = merged;
                    mOpenAt = mNow;
                }
                return;
            }
        }

        Row row = new Row();
        row.id = mRows.size() + 1;
        row.emitAt = mNow;
        row.en = text;
        row.complete = SentenceSplitter.isComplete(text);
        row.structural = structural;
        mRows.add(row);
        translate(row);

        mLastId = row.id;
        mLastText = text;
        mLastAt = mNow;
        if (structural || row.complete) {
            mOpenId = 0;
            mOpenText = null;
        } else {
            mOpenId = row.id;
            mOpenText = row.en;
            mOpenAt = mNow;
        }
    }

    private static Row find(long id) {
        for (int i = 0; i < mRows.size(); i++) {
            if (mRows.get(i).id == id) {
                return mRows.get(i);
            }
        }
        return null;
    }

    private static void translate(Row row) {
        long start = Math.max(mMtClock, (long) mNow);
        long t0 = System.currentTimeMillis();
        String zh = "";
        try {
            zh = MT.translate(row.en);
        } catch (Throwable t) {
            zh = "(失败)";
            row.flags.add("MTFAIL");
        }
        int cost = (int) (System.currentTimeMillis() - t0);
        mMtClock = start + cost;
        mTotalMt += cost;
        row.mtCost = cost;
        row.zh = zh == null ? "" : zh;
        row.latency = (int) (mMtClock - mNow);
        int backlog = (int) Math.max(0, (mMtClock - mNow + 299) / 300);
        if (backlog > mMaxBacklog) {
            mMaxBacklog = backlog;
        }
        judge(row);
    }

    /** 自动挑毛病：不管翻译对不对，先把「人能看出不对」的形态挑出来 */
    private static void judge(Row r) {
        int wc = r.wc();
        if (!r.complete) {
            r.flags.add("HALF");
        }
        if (wc < 3) {
            r.flags.add("TINY");
        }
        if (wc > 24) {
            r.flags.add("LONG");
        }
        String zh = r.zh;
        if (zh == null || zh.isEmpty()) {
            r.flags.add("SHORTZH");
            return;
        }
        if (repeats(zh)) {
            r.flags.add("REPEAT");
        }
        if (zh.matches(".*[A-Za-z]{3,}.*")) {
            r.flags.add("ENLEFT");
        }
        int cjk = 0;
        for (int i = 0; i < zh.length(); i++) {
            if (zh.charAt(i) >= 0x4E00 && zh.charAt(i) <= 0x9FFF) {
                cjk++;
            }
        }
        if (cjk < 3) {
            r.flags.add("SHORTZH");
        }
        // 一个英文词大约对应 1.2~2.2 个汉字，超出去就是漏译或加戏
        double ratio = wc == 0 ? 0 : (double) cjk / wc;
        if (ratio < 0.7 || ratio > 3.4) {
            r.flags.add("RATIO");
        }
        if (wc >= 8 && r.latency > 1500) {
            r.flags.add("LAG");
        }
    }

    /** 同一小段（1~6 字）连着出现 3 次以上：机翻打转的典型形态 */
    private static boolean repeats(String s) {
        int n = s.length();
        for (int len = 1; len <= 6; len++) {
            for (int i = 0; i + len * 3 <= n; i++) {
                String unit = s.substring(i, i + len);
                if (unit.trim().isEmpty()) {
                    continue;
                }
                boolean cjk = false;
                for (int q = 0; q < unit.length(); q++) {
                    char ch = unit.charAt(q);
                    if (ch >= 0x4E00 && ch <= 0x9FFF) {
                        cjk = true;
                        break;
                    }
                }
                if (!cjk) {
                    continue;
                }
                boolean all = true;
                for (int k = 1; k < 3; k++) {
                    if (!s.startsWith(unit, i + len * k)) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String safeTranslate(String en) {
        try {
            return MT.translate(en);
        } catch (Throwable t) {
            return "(失败)";
        }
    }

    private static int wordCount(String s) {
        return Text.wordCount(s);
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
