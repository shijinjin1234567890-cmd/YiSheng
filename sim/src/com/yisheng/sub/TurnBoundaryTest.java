package com.yisheng.sub;

public final class TurnBoundaryTest {
    public static void main(String[] args) {
        SentenceSplitter splitter = new SentenceSplitter();
        splitter.push("thank you");
        splitter.push("we recalibrate the instruments");
        check("thank you".equals(splitter.pollReady()));
        check("we recalibrate the instruments".equals(splitter.pollReady()));
        splitter.push("good morning");
        check("good morning".equals(splitter.takeRest(500)));
        splitter.push("we are going to");
        check(splitter.takeRest(500) == null);
        check("we are going to".equals(splitter.takeRest(800)));
        check(!SentenceSplitter.isComplete("we and the others"));
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
