package com.yisheng.sub;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 还原专有名词的大小写。
 *
 * Vosk 吐出来的英文全是小写，而翻译模型是区分大小写的：
 *   "president trump"  → 模型把 trump 当普通名词 → 「总统王位」
 *   "President Trump"  → 「特朗普总统」
 *   "oval office"      → 「奥瓦尔办公室」
 *   "Oval Office"      → 「总统办公室」
 * 这一层不改词、不改语序，只把该大写的词大写，翻译质量立刻不一样。
 *
 * 只收「基本不会歧义」的词：apple / amazon / windows / turkey 这类
 * 既是普通名词又是品牌名的，宁可不收，免得「one apple a day」变成「苹果公司」。
 */
final class NounFix {

    /** 小写形式|正确写法（可以有空格，按词匹配） */
    private static final String[] TABLE = {
            // 政要
            "trump|Trump", "biden|Biden", "harris|Harris", "obama|Obama",
            "clinton|Clinton", "putin|Putin", "zelensky|Zelensky", "macron|Macron",
            "merkel|Merkel", "modi|Modi", "musk|Musk", "bezos|Bezos",
            "xi jinping|Xi Jinping",
            // 人物
            "oprah|Oprah", "messi|Messi", "ronaldo|Ronaldo", "lebron|LeBron",
            "bieber|Bieber", "taylor swift|Taylor Swift", "kanye|Kanye",
            // 机构 / 地点
            "white house|White House", "oval office|Oval Office",
            "united states|United States", "supreme court|Supreme Court",
            "pentagon|Pentagon", "congress|Congress", "senate|Senate",
            "new york|New York", "los angeles|Los Angeles",
            "san francisco|San Francisco", "silicon valley|Silicon Valley",
            "wall street|Wall Street", "hong kong|Hong Kong",
            "dow jones|Dow Jones",
            "dow jones industrial average|Dow Jones Industrial Average",
            "s and p|S&P", "s and p 500|S&P 500", "nasdaq|Nasdaq",
            "middle east|Middle East", "european union|European Union",
            "federal reserve|Federal Reserve", "secret service|Secret Service",
            "world health organization|World Health Organization",
            // 国家 / 城市
            "america|America", "american|American", "china|China",
            "chinese|Chinese", "russia|Russia", "russian|Russian",
            "ukraine|Ukraine", "ukrainian|Ukrainian", "israel|Israel",
            "israeli|Israeli", "iran|Iran", "iranian|Iranian", "iraq|Iraq",
            "gaza|Gaza", "japan|Japan", "japanese|Japanese", "korea|Korea",
            "korean|Korean", "india|India", "indian|Indian", "canada|Canada",
            "mexico|Mexico", "australia|Australia", "germany|Germany",
            "france|France", "italy|Italy", "spain|Spain", "europe|Europe",
            "britain|Britain", "british|British", "england|England",
            "london|London", "paris|Paris", "washington|Washington",
            "beijing|Beijing", "shanghai|Shanghai", "shenzhen|Shenzhen",
            "tokyo|Tokyo", "moscow|Moscow", "kyiv|Kyiv", "california|California",
            "texas|Texas", "florida|Florida", "hawaii|Hawaii",
            // 公司 / 产品
            "google|Google", "microsoft|Microsoft", "samsung|Samsung",
            "huawei|Huawei", "tesla|Tesla", "nvidia|Nvidia", "openai|OpenAI",
            "chatgpt|ChatGPT", "tiktok|TikTok", "youtube|YouTube",
            "netflix|Netflix", "facebook|Facebook", "instagram|Instagram",
            "twitter|Twitter", "iphone|iPhone", "starbucks|Starbucks",
            "disney|Disney", "pixar|Pixar", "hollywood|Hollywood",
            "nasa|NASA", "nba|NBA", "fbi|FBI", "cia|CIA", "nato|NATO",
    };

    /** 称谓：后面跟着大写名字时才大写，避免 "the president said" 也被改 */
    private static final String[] TITLES = {
            "president", "vice president", "secretary", "senator", "governor",
            "minister", "general", "colonel", "chairman", "ceo", "mayor"};

    private static final Map<String, String> MAP = new HashMap<String, String>();
    private static final Set<String> TITLE_SET = new HashSet<String>();
    /** 常见人名：用来纠正识别器的固定误听（present → President） */
    private static final Set<String> NAMES = new HashSet<String>();
    private static final int MAX_LEN;

    static {
        int max = 1;
        for (int i = 0; i < TABLE.length; i++) {
            int bar = TABLE[i].indexOf('|');
            String k = TABLE[i].substring(0, bar);
            MAP.put(k, TABLE[i].substring(bar + 1));
            int words = k.split(" ").length;
            if (words > max) {
                max = words;
            }
        }
        MAX_LEN = max;
        for (int i = 0; i < TITLES.length; i++) {
            TITLE_SET.add(TITLES[i]);
        }
        String[] names = {"trump", "biden", "harris", "obama", "clinton", "putin",
                "zelensky", "macron", "merkel", "modi", "musk", "xi"};
        for (int i = 0; i < names.length; i++) {
            NAMES.add(names[i]);
        }
    }

    private NounFix() {
    }

    static String apply(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String[] tok = text.trim().split(" ");
        String[] pre = new String[tok.length];
        String[] core = new String[tok.length];
        String[] post = new String[tok.length];
        for (int i = 0; i < tok.length; i++) {
            String[] p = split(tok[i]);
            pre[i] = p[0];
            core[i] = p[1];
            post[i] = p[2];
        }

        java.util.List<String> out = new java.util.ArrayList<String>();
        int i = 0;
        while (i < tok.length) {
            // 识别器最常犯的错：President 听成 present（"at present trump" → 「在特朗普」）
            if (core[i].equalsIgnoreCase("present") && i + 1 < tok.length
                    && NAMES.contains(core[i + 1].toLowerCase())) {
                out.add(pre[i] + "President" + post[i]);
                i++;
                continue;
            }
            int matched = 0;
            String rep = null;
            for (int len = Math.min(MAX_LEN, tok.length - i); len >= 1; len--) {
                if (core[i].isEmpty()) {
                    break;
                }
                StringBuilder key = new StringBuilder(core[i].toLowerCase());
                boolean ok = true;
                for (int k = 1; k < len; k++) {
                    if (core[i + k].isEmpty()) {
                        ok = false;
                        break;
                    }
                    key.append(' ').append(core[i + k].toLowerCase());
                }
                if (!ok) {
                    continue;
                }
                rep = MAP.get(key.toString());
                if (rep != null) {
                    matched = len;
                    break;
                }
            }
            if (rep != null) {
                out.add(pre[i] + rep + post[i + matched - 1]);
                i += matched;
            } else {
                out.add(tok[i]);
                i++;
            }
        }

        // 第二遍：称谓后面跟着大写名字才把称谓也大写
        for (int k = 0; k + 1 < out.size(); k++) {
            String w = split(out.get(k))[1].toLowerCase();
            if (!TITLE_SET.contains(w)) {
                continue;
            }
            String nx = split(out.get(k + 1))[1];
            if (nx.isEmpty() || !Character.isUpperCase(nx.charAt(0))) {
                continue;
            }
            String[] p = split(out.get(k));
            if (p[1].isEmpty()) {
                continue;
            }
            out.set(k, p[0] + Character.toUpperCase(p[1].charAt(0)) + p[1].substring(1) + p[2]);
        }

        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < out.size(); k++) {
            if (k > 0) {
                sb.append(' ');
            }
            sb.append(out.get(k));
        }
        return sb.toString();
    }

    /** 拆成「前标点 / 词 / 后标点」，逗号句号不算词的一部分 */
    private static String[] split(String token) {
        int a = 0;
        int b = token.length();
        while (a < b && !Character.isLetterOrDigit(token.charAt(a))) {
            a++;
        }
        while (b > a && !Character.isLetterOrDigit(token.charAt(b - 1))) {
            b--;
        }
        return new String[]{token.substring(0, a), token.substring(a, b), token.substring(b)};
    }
}
