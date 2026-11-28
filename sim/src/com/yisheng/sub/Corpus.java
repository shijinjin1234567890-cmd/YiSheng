package com.yisheng.sub;

/**
 * 模拟语料：每一条都是「Vosk 英文小模型真实会吐出来的东西」——
 * 全小写、无标点、经常切在从句中间、偶尔把专名听错。
 *
 * gaps[i] 是第 i 个片段说完之后静音多少毫秒。真实场景里：
 *   < 500ms  说话人换气，识别器会自己切一段
 *   500~1200 短语之间的小停顿
 *   > 1500   一句说完（App 在 1.5 秒时把攒着的话交出去）
 */
final class Corpus {

    static final class Case {
        final String name;
        final String kind;
        final String[] frags;
        final int[] gaps;

        Case(String name, String kind, String[] frags, int[] gaps) {
            this.name = name;
            this.kind = kind;
            this.frags = frags;
            this.gaps = gaps;
        }
    }

    private static Case c(String name, String kind, String[] frags, int... gaps) {
        return new Case(name, kind, frags, gaps);
    }

    static Case[] all() {
        return new Case[]{

                // ================= 新闻 / 简报 =================
                c("白宫简报", "新闻",
                        new String[]{
                                "good afternoon everyone thanks for being here",
                                "chen's but first some remarks",
                                "and eleven o'clock at present trump",
                                "will address the nation from the oval office",
                                "last things over our great country",
                                "we are going to keep fighting for the american people"},
                        700, 500, 400, 1100, 500, 2000),

                c("记者追问", "新闻",
                        new String[]{
                                "mr president can you tell us",
                                "whether the deal will be signed",
                                "before the end of this week",
                                "i'm not going to comment on that",
                                "we will have an announcement",
                                "very soon thank you"},
                        600, 500, 1600, 600, 400, 2000),

                c("灾情报道", "新闻",
                        new String[]{
                                "a powerful storm moved through the region",
                                "overnight leaving thousands",
                                "without power",
                                "officials say at least seven people",
                                "have been injured and the governor",
                                "has declared a state of emergency"},
                        500, 400, 900, 500, 400, 2000),

                c("财经播报", "新闻",
                        new String[]{
                                "the dow jones industrial average",
                                "fell one point two percent today",
                                "that's the biggest drop",
                                "since march as investors reacted",
                                "to the latest inflation data",
                                "which came in at three point five percent"},
                        600, 700, 500, 600, 500, 2000),

                c("体育采访", "新闻",
                        new String[]{
                                "that was an unbelievable finish",
                                "i mean he hit that shot",
                                "from way beyond the arc",
                                "and the crowd just went crazy",
                                "we've been working on that",
                                "all season long"},
                        500, 400, 500, 700, 500, 2000),

                c("国际新闻", "新闻",
                        new String[]{
                                "the summit in geneva ended",
                                "without a joint statement",
                                "both sides described the talks as",
                                "frank and constructive",
                                "and agreed to meet again",
                                "in paris next spring"},
                        500, 900, 500, 800, 600, 2000),

                // ================= 影视对白 =================
                c("吵架台词", "影视",
                        new String[]{
                                "you don't get to walk away from this",
                                "not after everything",
                                "i gave you ten years of my life",
                                "and you threw it away",
                                "for what huh",
                                "for a job"},
                        500, 800, 500, 900, 700, 2000),

                c("悬疑独白", "影视",
                        new String[]{
                                "the truth is i never wanted any of this",
                                "but when you find something",
                                "that nobody else can see",
                                "you have two choices",
                                "you either walk away",
                                "or you burn it all down"},
                        700, 500, 600, 900, 700, 2000),

                c("喜剧快嘴", "影视",
                        new String[]{
                                "so i walk into the office this morning",
                                "and my boss is standing there",
                                "holding my coffee mug",
                                "and he goes hey guess what",
                                "you're fired",
                                "and i'm like what"},
                        350, 350, 400, 500, 700, 2000),

                c("情话", "影视",
                        new String[]{
                                "i've been thinking about you",
                                "every single day since we met",
                                "and i know it sounds crazy",
                                "because we barely know each other",
                                "but i can't stop",
                                "i just can't"},
                        600, 500, 700, 600, 900, 2000),

                c("法庭陈述", "影视",
                        new String[]{
                                "ladies and gentlemen of the jury",
                                "the evidence before you is clear",
                                "my client was not there that night",
                                "three witnesses have testified",
                                "that they saw him",
                                "two hundred miles away"},
                        700, 600, 800, 500, 700, 2000),

                c("战争片命令", "影视",
                        new String[]{
                                "listen up we move at zero four hundred",
                                "i want first squad on the left flank",
                                "second squad takes the ridge",
                                "no radio contact until we are in position",
                                "and nobody fires",
                                "until i give the order"},
                        400, 450, 400, 600, 700, 2000),

                // ================= 教学口播 =================
                c("英语教学", "教学",
                        new String[]{
                                "so today we're going to talk about",
                                "how to improve your english listening skills",
                                "step by step",
                                "and the first thing you need to do",
                                "is stop translating in your head",
                                "just listen to the whole sentence"},
                        500, 500, 900, 500, 600, 2000),

                c("编程教程", "教学",
                        new String[]{
                                "the problem with this approach",
                                "is that every time you call the function",
                                "it creates a new array",
                                "which means you're allocating memory",
                                "over and over again",
                                "so instead we should reuse the buffer"},
                        600, 500, 500, 600, 700, 2000),

                c("健身教练", "教学",
                        new String[]{
                                "alright let's go over the squat",
                                "first your feet should be",
                                "about shoulder width apart",
                                "and keep your chest up",
                                "don't let your knees",
                                "cave inward on the way up"},
                        500, 400, 700, 500, 600, 2000),

                c("烹饪教程", "教学",
                        new String[]{
                                "now add the garlic and the ginger",
                                "and stir for about thirty seconds",
                                "you want it fragrant",
                                "but not brown",
                                "then pour in the soy sauce",
                                "and let it reduce"},
                        450, 500, 800, 600, 500, 2000),

                c("理财科普", "教学",
                        new String[]{
                                "the first thing you need to understand",
                                "is how compound interest works",
                                "if you invest a thousand dollars",
                                "at seven percent a year",
                                "after thirty years",
                                "you'll have almost eight thousand"},
                        500, 600, 500, 500, 700, 2000),

                // ================= Vlog / 采访 =================
                c("街头采访", "Vlog",
                        new String[]{
                                "excuse me can i ask you a question",
                                "sure go ahead",
                                "what do you think about",
                                "people working from home",
                                "honestly i think it's great",
                                "i get so much more done"},
                        500, 900, 400, 600, 500, 2000),

                c("旅行Vlog", "Vlog",
                        new String[]{
                                "we just got to kyoto",
                                "and the temples here are incredible",
                                "we woke up at five in the morning",
                                "to beat the crowds",
                                "and honestly it was worth it",
                                "look at this"},
                        700, 500, 600, 500, 800, 2000),

                c("名人访谈", "Vlog",
                        new String[]{
                                "when you were starting out",
                                "did you ever think you'd get here",
                                "not in a million years",
                                "i was sleeping on a friend's couch",
                                "and auditioning for anything",
                                "that would pay the rent"},
                        600, 800, 500, 600, 500, 2000),

                c("数码开箱", "Vlog",
                        new String[]{
                                "alright so this is the new model",
                                "and the first thing you notice",
                                "is how light it is",
                                "it's like two hundred grams lighter",
                                "than the previous generation",
                                "which is kind of insane"},
                        600, 400, 500, 600, 700, 2000),

                c("播客闲聊", "Vlog",
                        new String[]{
                                "i think the interesting thing here",
                                "is that nobody saw it coming",
                                "everyone was looking at the hardware",
                                "and meanwhile the software",
                                "quietly became the whole product",
                                "and that's the lesson"},
                        600, 500, 600, 500, 700, 2000),

                // ================= 演讲 / 发布会 =================
                c("TED演讲", "演讲",
                        new String[]{
                                "so i want to start with a question",
                                "why do we keep making the same mistakes",
                                "again and again",
                                "and the answer i found",
                                "after fifteen years of research",
                                "is surprisingly simple"},
                        700, 500, 800, 500, 600, 2000),

                c("毕业致辞", "演讲",
                        new String[]{
                                "to the class of twenty twenty six",
                                "you're graduating into a world",
                                "that looks nothing like",
                                "the one you imagined",
                                "four years ago",
                                "and that's actually a gift"},
                        600, 500, 400, 400, 700, 2000),

                c("产品发布会", "演讲",
                        new String[]{
                                "we redesigned the entire camera system",
                                "with a larger sensor",
                                "and a new image processor",
                                "the result is two stops",
                                "better in low light",
                                "and it's the best camera we've ever shipped"},
                        700, 500, 500, 800, 600, 2000),

                // ================= 难例 =================
                c("快语速无连词", "难例",
                        new String[]{
                                "she kept walking down the empty street",
                                "wondering whether anyone would ever come looking",
                                "for her in this strange little town",
                                "where everybody knew everybody",
                                "and nobody said a word"},
                        300, 300, 400, 500, 2000),

                c("定语从句嵌套", "难例",
                        new String[]{
                                "the man that i met yesterday at the conference",
                                "told me that he would come back tomorrow",
                                "if the weather is good enough",
                                "for the flight to land",
                                "and that we should wait for his call"},
                        250, 350, 400, 500, 2000),

                c("数字价格密集", "难例",
                        new String[]{
                                "the package costs four hundred and ninety nine dollars",
                                "and it ships on november twenty first",
                                "you can return it within thirty days",
                                "for a full refund",
                                "minus the shipping fee of fifteen dollars"},
                        400, 500, 600, 500, 2000),

                c("短感叹连发", "难例",
                        new String[]{
                                "wow",
                                "no way",
                                "look at that",
                                "unbelievable",
                                "did you see it",
                                "i told you"},
                        400, 400, 500, 400, 500, 2000),

                c("口吃重复", "难例",
                        new String[]{
                                "i i i mean it was",
                                "it was my my my fault",
                                "i didn't didn't know",
                                "what else could i do"},
                        300, 400, 500, 2000),

                // ================= 歌曲 / 噪音 =================
                c("歌词", "音乐",
                        new String[]{
                                "we were young and we were free",
                                "dancing in the pouring rain",
                                "oh oh oh",
                                "and i still hear your voice",
                                "every time it rains"},
                        400, 300, 600, 500, 2000),

                c("纯拟声", "音乐",
                        new String[]{
                                "oh yeah oh yeah",
                                "na na na",
                                "mmm hmm",
                                "la la la la"},
                        300, 300, 300, 1500),

                // ================= 专名 =================
                c("人名", "专名",
                        new String[]{
                                "i met tiffany at the coffee shop",
                                "and she said her brother michael",
                                "just moved to seattle",
                                "to work for amazon",
                                "which is kind of a big deal"},
                        500, 500, 500, 600, 2000),

                c("公司产品", "专名",
                        new String[]{
                                "apple announced the new iphone",
                                "and google responded with the pixel",
                                "microsoft is still pushing windows",
                                "and meta is betting everything",
                                "on the metaverse"},
                        500, 500, 500, 600, 2000),

                c("城市国家", "专名",
                        new String[]{
                                "we flew from london to tokyo",
                                "with a stop in dubai",
                                "and then took a train",
                                "down to kyoto",
                                "it took about twenty hours"},
                        500, 600, 500, 500, 2000),

                c("角色名", "专名",
                        new String[]{
                                "harry looked at hermione",
                                "and said you know what",
                                "we should go back to hogwarts",
                                "because voldemort",
                                "is coming back"},
                        500, 500, 600, 500, 2000),

                // ================= 其它场景 =================
                c("电视广告", "广告",
                        new String[]{
                                "this holiday season",
                                "give the gift of time",
                                "with the new smart watch",
                                "now just one ninety nine",
                                "while supplies last"},
                        600, 700, 600, 700, 2000),

                c("纪录片旁白", "纪录片",
                        new String[]{
                                "for thousands of years",
                                "these rivers have shaped",
                                "the lives of everyone",
                                "who lived along them",
                                "and then in nineteen sixty two",
                                "everything changed"},
                        800, 500, 500, 600, 500, 2000),

                c("游戏解说", "解说",
                        new String[]{
                                "oh he's going in",
                                "he's going in alone",
                                "that's a terrible idea",
                                "and he just got punished",
                                "yeah that's what happens"},
                        300, 300, 400, 500, 2000),

                // ================= 新增：用户常刷的内容 =================
                c("脱口秀", "脱口秀",
                        new String[]{
                                "so i was at the grocery store the other day",
                                "and i see this guy in the produce section",
                                "he's squeezing every single avocado",
                                "like he's checking for diamonds or something",
                                "i just stood there thinking dude",
                                "it's a vegetable not a lottery ticket"},
                        600, 500, 500, 700, 600, 2500),

                c("说唱快嘴", "Rap",
                        new String[]{
                                "yo check the mic one two one two",
                                "i came from the bottom now we on the roof",
                                "they said i couldn't do it look at me now",
                                "whole city on my back i don't know how",
                                "stacking up the paper every single day",
                                "haters keep talking but they got nothing to say"},
                        300, 200, 250, 200, 300, 2000),

                c("连麦对话", "多人",
                        new String[]{
                                "so what do you think about the new policy",
                                "honestly i'm not sure it's going to work",
                                "why do you say that",
                                "because last time they tried something like this",
                                "it completely backfired within a month",
                                "fair point but the situation is different now"},
                        700, 900, 500, 700, 800, 2500),

                c("直播带货", "带货",
                        new String[]{
                                "okay guys this is the last call for the discount",
                                "the price goes back up at midnight",
                                "we already sold two thousand units tonight",
                                "if you're on the fence just grab one",
                                "you can always return it if you don't like it",
                                "type the code in the comments for free shipping"},
                        400, 400, 500, 400, 500, 2000),

                c("体育解说", "解说",
                        new String[]{
                                "and here comes the counter attack",
                                "three on two he passes it to the left",
                                "he shoots and it's in the back of the net",
                                "what a goal absolutely unstoppable",
                                "the keeper had no chance there"},
                        250, 300, 300, 400, 2000),

                c("播客辩论", "多人",
                        new String[]{
                                "i think the problem with your argument is",
                                "you're assuming the market will stay rational",
                                "but markets are driven by fear and greed",
                                "not by some perfect model",
                                "that's exactly why we need regulation",
                                "no regulation is what creates the bubbles"},
                        600, 500, 600, 500, 700, 2500),
        };
    }
}
