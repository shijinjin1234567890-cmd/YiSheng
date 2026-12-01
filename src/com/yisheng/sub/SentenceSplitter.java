package com.yisheng.sub;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 语义断句器（v2：按「片段边界」合并，不再在句子中间找切点）。
 *
 * 问题：Vosk 的英文小模型不输出标点，只按「声学停顿 / 最长时长」切段，
 * 于是经常切出没有谓语的碎片——"and eleven o'clock at present trump"。
 * 这种碎片单独送去翻译，中文必然只剩半截。
 *
 * v1 的做法是在攒起来的词流里「找切点」，结果更糟：切点落在从句中间，
 * 把 "the problem with this approach is that every time you call the function"
 * 切成 "…every time" / "you call the function"，两边都不成话。
 *
 * v2 换了个思路：**只承认 Vosk 自己的切段点**。
 *   · 一段能独立成句（有谓语、不吊在虚词上）→ 直接放出去；
 *   · 不能独立 → 和下一段拼起来再看，直到能成句；
 *   · 拼的时候如果下一段本身是新的分句开头（and / but / so / then …），
 *     就把前面那段先放出去，别让它拖着好句子一起变成一坨；
 *   · 真有一段特别长（>=20 词）还成不了句，才退回内部切一刀兜底。
 */
final class SentenceSplitter {

    private static final int MIN_EMIT = 3;     // 少于 3 词不单独上屏（"wow" 这种等停顿再说）
    private static final int COMFY_EMIT = 4;   // 到 4 词就算完整也不等了，先给用户看
    private static final int HARD_WORDS = 20;  // 一段话攒到 20 词还不成句，只能硬切
    private static final int HOLD_WORDS = 18;  // 压到 18 词，说什么也得交
    static final int HOLD_QUIET_MS = 800;
    private static final int MAX_SENTENCE = 220;

    /** 新分句开头的强信号词 */
    private static final Set<String> STRONG = new HashSet<String>(Arrays.asList(
            "and", "but", "so", "because", "cause", "then", "well", "okay", "ok",
            "now", "anyway", "however", "actually", "basically", "also", "still",
            "instead", "though", "although", "unless", "until", "plus", "yet",
            "otherwise", "finally", "meanwhile", "besides", "whereas"));

    /** 不能出现在句尾的词：后面必须还有东西 */
    private static final Set<String> BAD_TAIL = new HashSet<String>(Arrays.asList(
            "the", "a", "an", "of", "to", "in", "on", "at", "for", "with", "by",
            "from", "about", "than", "as", "that", "which", "who", "whose", "into",
            "between", "during", "after", "before", "while", "if", "when", "or",
            "nor", "my", "your", "his", "her", "its", "our", "their", "not", "very",
            "more", "most", "be", "been", "being", "is", "are", "was", "were",
            "do", "does", "did", "have", "has", "had", "will", "would", "could",
            "should", "can", "may", "might", "must", "gonna", "wanna", "gotta"));

    /**
     * 不能起头的词：如果下一个片段以这些词开头，说明它还在接着上一句说，
     * 上一句就不能算说完。典型："officials say at least seven people" | "have been injured…"。
     */
    private static final Set<String> NO_START = new HashSet<String>(Arrays.asList(
            "of", "to", "in", "on", "at", "for", "with", "by", "from", "about", "than",
            "as", "into", "over", "under", "during", "through", "between", "after",
            "before", "without", "within", "across", "along", "against", "toward",
            "that", "which", "who", "whose", "whom", "because", "if", "while", "unless",
            "although", "though", "or", "nor", "not", "very", "more", "most",
            "have", "has", "had", "having", "is", "are", "was", "were", "am", "be",
            "been", "being", "will", "would", "can", "could", "should", "shall", "may",
            "might", "must", "do", "does", "did", "don't", "doesn't", "didn't", "won't",
            "isn't", "aren't", "wasn't", "weren't", "haven't", "hasn't", "hadn't",
            "couldn't", "wouldn't", "shouldn't", "can't"));

    /** "on that" / "about that" 里的 that 是代词，句子到这儿是完整的 */
    private static final Set<String> PREP_LIKE = new HashSet<String>(Arrays.asList(
            "on", "about", "like", "with", "at", "in", "for", "of", "after", "before",
            "than", "to", "from", "by"));

    /** 助动词 / 系动词 / 缩写形式：出现一个就说明有谓语 */
    private static final Set<String> AUX = new HashSet<String>(Arrays.asList(
            "am", "is", "are", "was", "were", "be", "been", "being",
            "do", "does", "did", "have", "has", "had", "having",
            "will", "would", "can", "could", "should", "shall", "may", "might",
            "must", "gonna", "wanna", "gotta", "ain't",
            "don't", "doesn't", "didn't", "won't", "isn't", "aren't", "wasn't",
            "weren't", "haven't", "hasn't", "hadn't", "wouldn't", "couldn't",
            "shouldn't", "can't", "cannot",
            "i'm", "i've", "i'll", "i'd", "you're", "you've", "you'll", "you'd",
            "he's", "she's", "it's", "we're", "we've", "we'll", "they're",
            "they've", "they'll", "that's", "there's", "here's", "what's", "let's"));

    /** 能当主语/主格用的词：出现在 -s 词前面，这个 -s 词才算谓语 */
    private static final Set<String> SUBJ = new HashSet<String>(Arrays.asList(
            "i", "you", "he", "she", "it", "we", "they", "who", "that", "which",
            "there", "this", "these", "those", "someone", "somebody", "anyone",
            "everyone", "nobody", "nothing", "something", "people"));

    /** 常见动词（含不规则过去式）。不收 hit/ship 这类同形名词的除外——它们确实常作动词 */
    private static final Set<String> VERBS = new HashSet<String>(Arrays.asList(
            // 高频不规则
            "go", "goes", "went", "gone", "get", "gets", "got", "gotten", "make",
            "makes", "made", "take", "takes", "took", "taken", "give", "gives",
            "gave", "given", "see", "sees", "saw", "seen", "say", "says", "said",
            "tell", "tells", "told", "think", "thinks", "thought", "know", "knows",
            "knew", "known", "come", "comes", "came", "want", "wants", "wanted",
            "need", "needs", "needed", "like", "likes", "liked", "love", "loves",
            "loved", "look", "looks", "looked", "find", "finds", "found", "feel",
            "feels", "felt", "keep", "keeps", "kept", "put", "puts", "let", "lets",
            "leave", "leaves", "left", "bring", "brings", "brought", "buy", "buys",
            "bought", "pay", "pays", "paid", "run", "runs", "ran", "sit", "sits",
            "sat", "stand", "stands", "stood", "hold", "holds", "held", "hear",
            "hears", "heard", "hit", "hits", "meet", "meets", "met", "become",
            "becomes", "became", "begin", "begins", "began", "begun", "break",
            "breaks", "broke", "broken", "throw", "throws", "threw", "thrown",
            "wear", "wears", "wore", "worn", "send", "sends", "sent", "spend",
            "spends", "spent", "build", "builds", "built", "teach", "teaches",
            "taught", "catch", "catches", "caught", "fight", "fights", "fought",
            "sell", "sells", "sold", "lose", "loses", "lost", "win", "wins", "won",
            "sleep", "sleeps", "slept", "eat", "eats", "ate", "eaten", "drink",
            "drinks", "drank", "drunk", "grow", "grows", "grew", "grown", "draw",
            "draws", "drew", "drawn", "fly", "flies", "flew", "flown", "fall",
            "falls", "fell", "fallen", "forget", "forgets", "forgot", "forgotten",
            // 高频规则
            "play", "plays", "played", "work", "works", "worked", "try", "tries",
            "tried", "ask", "asks", "asked", "mean", "means", "meant", "call",
            "calls", "called", "turn", "turns", "turned", "show", "shows", "showed",
            "shown", "start", "starts", "started", "stop", "stops", "stopped",
            "help", "helps", "helped", "move", "moves", "moved", "live", "lives",
            "lived", "believe", "believes", "believed", "understand", "understands",
            "understood", "remind", "reminds", "reminded", "explain", "explains",
            "explained", "improve", "improves", "improved", "practice", "practiced",
            "learn", "learns", "learned", "study", "studies", "studied", "watch",
            "watches", "watched", "listen", "listens", "listened", "speak", "speaks",
            "spoke", "spoken", "stick", "sticks", "stuck", "dare", "dares", "dared",
            "hope", "hopes", "hoped", "wish", "wishes", "wished", "remember",
            "remembers", "matter", "matters", "happen", "happens", "happened",
            "miss", "misses", "missed", "kill", "kills", "killed", "save", "saves",
            "saved", "open", "opens", "opened", "close", "closes", "closed", "walk",
            "walks", "walked", "drive", "drives", "drove", "wait", "waits", "waited",
            // 健身 / 运动（祈使句高频，之前漏了会误判成半句）
            "cave", "caves", "caved", "squeeze", "squeezes", "squeezed", "brace",
            "braces", "braced", "tuck", "tucks", "tucked", "bend", "bends", "bent",
            "lift", "lifts", "lifted", "raise", "raises", "raised", "lower",
            "lowers", "lowered", "extend", "extends", "extended", "rotate",
            "rotates", "rotated", "inhale", "inhales", "inhaled", "exhale",
            "exhales", "exhaled",
            "agree", "agrees", "agreed", "decide", "decides", "decided", "expect",
            "expects", "expected", "promise", "promises", "promised",
            // 生活/教学/新闻里高频，之前全漏了
            "add", "adds", "added", "pour", "pours", "poured", "stir", "stirs",
            "stirred", "mix", "mixes", "mixed", "cut", "cuts", "cook", "cooks",
            "cooked", "bake", "bakes", "baked", "boil", "boils", "boiled", "serve",
            "serves", "served", "measure", "measures", "measured", "check", "checks",
            "checked", "pick", "picks", "picked", "drop", "drops", "dropped", "push",
            "pushes", "pushed", "pull", "pulls", "pulled", "ship", "ships", "shipped",
            "sign", "signs", "signed", "announce", "announces", "announced", "respond",
            "responds", "responded", "arrive", "arrives", "arrived", "travel",
            "travels", "traveled", "land", "lands", "landed", "cost", "costs",
            "reduce", "reduces", "reduced", "create", "creates", "created", "call",
            "allocate", "allocates", "allocated", "reuse", "reuses", "reused",
            "invest", "invests", "invested", "retire", "retires", "retired",
            "declare", "declares", "declared", "injure", "injures", "injured",
            "address", "addresses", "addressed", "react", "reacts", "reacted",
            "ship", "ships", "shipped", "offer", "offers", "offered", "include",
            "includes", "included", "allow", "allows", "allowed", "avoid", "avoids",
            "avoided", "compare", "compares", "compared", "contain", "contains",
            "contained", "deliver", "delivers", "delivered", "describe", "describes",
            "described", "design", "designs", "designed", "develop", "develops",
            "developed", "enjoy", "enjoys", "enjoyed", "exist", "exists", "existed",
            "fail", "fails", "failed", "fill", "fills", "filled", "finish", "finishes",
            "finished", "fix", "fixes", "fixed", "follow", "follows", "followed",
            "gain", "gains", "gained", "guess", "guesses", "guessed", "hate", "hates",
            "hated", "hire", "hires", "hired", "introduce", "introduces", "introduced",
            "join", "joins", "joined", "judge", "judges", "judged", "launch",
            "launches", "launched", "lead", "leads", "led", "manage", "manages",
            "managed", "mention", "mentions", "mentioned", "notice", "notices",
            "noticed", "occur", "occurs", "occurred", "plan", "plans", "planned",
            "prefer", "prefers", "preferred", "prepare", "prepares", "prepared",
            "produce", "produces", "produced", "provide", "provides", "provided",
            "reach", "reaches", "reached", "realize", "realizes", "realized",
            "receive", "receives", "received", "recommend", "recommends",
            "recommended", "recover", "recovers", "recovered", "remain", "remains",
            "remained", "repeat", "repeats", "repeated", "replace", "replaces",
            "replaced", "report", "reports", "reported", "require", "requires",
            "required", "return", "returns", "returned", "rise", "rises", "rose",
            "risen", "seem", "seems", "seemed", "share", "shares", "shared", "sound",
            "sounds", "sounded", "stay", "stays", "stayed", "succeed", "succeeds",
            "succeeded", "suggest", "suggests", "suggested", "support", "supports",
            "supported", "supply", "supplies", "supplied", "survive", "survives",
            "survived", "test", "tests", "tested", "train", "trains", "trained",
            "treat", "treats", "treated", "trust", "trusts", "trusted", "visit",
            "visits", "visited", "vote", "votes", "voted", "wonder", "wonders",
            "wondered", "worry", "worries", "worried", "appear", "appears",
            "appeared", "apply", "applies", "applied", "argue", "argues", "argued"));

    /** 每个片段保留原始边界：只在 Vosk 自己切过的地方合并，绝不在句子中间动刀 */
    private final List<String[]> mFrags = new ArrayList<String[]>();

    void clear() {
        mFrags.clear();
    }

    boolean isEmpty() {
        return mFrags.isEmpty();
    }

    /** 投入一个 Vosk 片段（无标点、可能切在句中） */
    void push(String fragment) {
        if (fragment == null) {
            return;
        }
        String s = fragment.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            return;
        }
        String[] parts = s.split(" ");
        List<String> keep = new ArrayList<String>(parts.length);
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].isEmpty()) {
                keep.add(parts[i]);
            }
        }
        if (!keep.isEmpty()) {
            mFrags.add(keep.toArray(new String[keep.size()]));
        }
    }

    /** 取出一句已经断好的话；还没到能成句的地步就返回 null */
    String pollReady() {
        if (mFrags.isEmpty()) {
            return null;
        }
        int total = totalWords();
        if (mFrags.size() >= 2 && isShortReply(joinFrags(0, 1))
                && SUBJ.contains(cleanWord(mFrags.get(1)[0]))
                && isComplete(joinFrags(1, 2))) {
            return emitFirst(1);
        }
        if (total < MIN_EMIT) {
            return null;
        }

        // 1) 攒到第一个「能独立成句」的片段边界
        int acc = 0;
        for (int k = 0; k < mFrags.size(); k++) {
            acc += mFrags.get(k).length;
            if (acc < MIN_EMIT) {
                continue;
            }
            String pre = joinFrags(0, k + 1);
            if (isComplete(pre)) {
                // 下一段以 of / have / that 开头 → 它还在接着说，这句不能放
                boolean continues = k + 1 < mFrags.size()
                        && NO_START.contains(cleanWord(mFrags.get(k + 1)[0]));
                // 刚好够 4、5 个词时也先等一等，下一个片段很可能才是这句话的结尾
                if (!continues && (acc >= COMFY_EMIT || k == mFrags.size() - 1)) {
                    return emitFirst(k + 1);
                }
                continue;
            }
            if (acc >= HARD_WORDS) {
                break;
            }
        }

        // 2) 前缀凑不成句，但下一段本身就是新的分句开头（and / but / so / then…）：
        //    先把前缀放出去，别让它拖着后面那句一起变成一坨。
        for (int k = 0; k + 1 < mFrags.size(); k++) {
            int w = wordsUpTo(k + 1);
            if (w < MIN_EMIT || w > HARD_WORDS) {
                continue;
            }
            String nxt = mFrags.get(k + 1)[0];
            if (STRONG.contains(cleanWord(nxt)) && !isComplete(joinFrags(0, k + 1))) {
                return emitFirst(k + 1);
            }
        }

        // 3) 实在太长还成不了句，只能硬切一刀兜底
        if (total >= HOLD_WORDS) {
            return cutInternal();
        }
        return null;
    }

    /**
     * 说话人停下来了。只在这半句「看起来说完了」时才交；
     * 没说完就压住等下一段（压到 HOLD_QUIET_MS 还没等到才放）。
     */
    String takeRest(int quietMs) {
        if (mFrags.isEmpty()) {
            return null;
        }
        String s = joinFrags(0, mFrags.size());
        if (quietMs < HOLD_QUIET_MS && totalWords() < HOLD_WORDS && !isComplete(s)
                && !isShortReply(s)) {
            return null;
        }
        mFrags.clear();
        return s;
    }

    // ---------------- 内部实现 ----------------

    private static boolean isShortReply(String text) {
        return text.matches("(?i)yes|no|okay|thanks|thank you|good morning|good evening");
    }

    private int totalWords() {
        int n = 0;
        for (int i = 0; i < mFrags.size(); i++) {
            n += mFrags.get(i).length;
        }
        return n;
    }

    private int wordsUpTo(int frags) {
        int n = 0;
        for (int i = 0; i < frags && i < mFrags.size(); i++) {
            n += mFrags.get(i).length;
        }
        return n;
    }

    private String joinFrags(int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            String[] f = mFrags.get(i);
            for (int j = 0; j < f.length; j++) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(f[j]);
                if (sb.length() >= MAX_SENTENCE) {
                    return sb.toString();
                }
            }
        }
        return sb.toString();
    }

    private String emitFirst(int frags) {
        String s = joinFrags(0, frags);
        mFrags.subList(0, Math.min(frags, mFrags.size())).clear();
        return s;
    }

    /** 兜底：把攒着的词当一条流，找最不坏的切点切一刀 */
    private String cutInternal() {
        List<String> words = new ArrayList<String>();
        for (int i = 0; i < mFrags.size(); i++) {
            String[] f = mFrags.get(i);
            for (int j = 0; j < f.length; j++) {
                words.add(f[j]);
            }
        }
        int n = words.size();
        int cut = -1;
        for (int i = Math.min(n - 2, HARD_WORDS); i >= 3; i--) {
            if (cutScore(words, i) >= 2 && isComplete(flat(words, 0, i))) {
                cut = i;
                break;
            }
        }
        if (cut < 0) {
            for (int i = Math.min(n - 2, HARD_WORDS); i >= 3; i--) {
                if (cutScore(words, i) > -50) {
                    cut = i;
                    break;
                }
            }
        }
        if (cut < 0) {
            cut = Math.min(6, n - 1);
        }
        String head = flat(words, 0, cut);
        mFrags.clear();
        if (cut < n) {
            mFrags.add(words.subList(cut, n).toArray(new String[n - cut]));
        }
        return head;
    }

    private static String flat(List<String> words, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(words.get(i));
        }
        return sb.toString();
    }

    private static int cutScore(List<String> words, int i) {
        String w = words.get(i);
        String prev = words.get(i - 1);
        if (BAD_TAIL.contains(cleanWord(prev))) {
            return -99;
        }
        int sc = 0;
        if (STRONG.contains(cleanWord(w))) {
            sc += 3;
        }
        if (i >= 5 && words.size() - i >= 3) {
            sc += 1;
        }
        return sc;
    }

    // ---------------- 完整性判据 ----------------

    /** 这句话能不能单独拿去翻译：必须有谓语，且不能吊在虚词上 */
    static boolean isComplete(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim();
        if (t.isEmpty()) {
            return false;
        }
        String[] raw = t.split("\\s+");
        if (raw.length < 2) {
            return false;
        }
        String last = cleanWord(raw[raw.length - 1]);
        if (last.isEmpty()) {
            return false;
        }
        if (BAD_TAIL.contains(last)) {
            boolean pronounThat = last.equals("that") && raw.length >= 2
                    && PREP_LIKE.contains(cleanWord(raw[raw.length - 2]));
            // "What else could I do" 的 do 是实义动词，不是助动词：疑问句里它作谓语
            boolean whMainVerb = (last.equals("do") || last.equals("did") || last.equals("does"))
                    && hasWh(raw);
            if (!pronounThat && !whMainVerb) {
                return false;
            }
        }
        return hasPredicate(raw);
    }

    /** 句子里有没有疑问词（what/how/why/when/where/who…） */
    private static boolean hasWh(String[] raw) {
        for (int i = 0; i < raw.length; i++) {
            String w = cleanWord(raw[i]);
            if (w.equals("what") || w.equals("how") || w.equals("why") || w.equals("when")
                    || w.equals("where") || w.equals("who") || w.equals("which")
                    || w.equals("whose") || w.equals("whom")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPredicate(String[] raw) {
        // 主格代词 + 动词 + 限定词宾语，例如 "we recalibrate the instruments"。
        // 对这类结构无需枚举领域动词，同时排除 "we and the team" 一类名词短语。
        if (raw.length >= 4 && cleanWord(raw[0]).matches("i|you|we|they")
                && cleanWord(raw[2]).matches("the|a|an|my|your|our|their")
                && cleanWord(raw[1]).matches("[a-z]{3,}")
                && !BAD_TAIL.contains(cleanWord(raw[1])) && !NO_START.contains(cleanWord(raw[1]))
                && !STRONG.contains(cleanWord(raw[1])) && !cleanWord(raw[1]).endsWith("ly")) {
            return true;
        }
        // 祈使句没有主语："Look at this" / "Call me back"
        if (raw.length >= 2 && VERBS.contains(cleanWord(raw[0]))) {
            return true;
        }
        // 句首就是系动词/助动词缩写："It's a vegetable..." / "That's the point" /
        // "There's a way" / "What's the plan" —— 这些一上来就有谓语了
        if (AUX.contains(cleanWord(raw[0]))) {
            return true;
        }
        for (int i = 1; i < raw.length; i++) {
            String t = cleanWord(raw[i]);
            if (t.isEmpty()) {
                continue;
            }
            if (AUX.contains(t) || VERBS.contains(t)) {
                return true;
            }
            if (t.length() > 3 && t.endsWith("ed") && !t.endsWith("eed")) {
                return true;
            }
            if (t.length() > 5 && t.endsWith("ing")) {
                return true;
            }
            if (t.length() > 3 && t.endsWith("es") && SUBJ.contains(cleanWord(raw[i - 1]))) {
                return true;
            }
            // 第三人称单数：只有前面是「能做主语」的词，才把它当动词，
            // 否则 "last things"、"these remarks" 会被误判成谓语
            if (t.length() > 3 && t.endsWith("s") && !t.endsWith("ss") && !t.endsWith("us")
                    && SUBJ.contains(cleanWord(raw[i - 1]))) {
                return true;
            }
        }
        return false;
    }

    private static String cleanWord(String w) {
        return w.replaceAll("[^A-Za-z']", "").toLowerCase();
    }
}
