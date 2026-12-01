package com.yisheng.mt;

import java.io.File;

/** Run with the same model directory and ONNX Runtime jar as the corpus harness. */
public final class OfflineTranslationTest {
    public static void main(String[] args) throws Exception {
        String doubled = "早上好。早上好。";
        check(doubled.equals(Translator.cleanRepetition("Good morning, good morning.", doubled)),
                "A repeated source greeting must stay repeated");
        check("谢谢".equals(Translator.cleanRepetition("Thanks.", "谢谢")),
                "Keep ordinary reduplication");
        check("下雨了。路滑。".equals(Translator.cleanRepetition("It is raining.", "下雨了。路滑。")),
                "Keep distinct clauses");
        Translator mt = new Translator(new File(args[0]), 4, 2);
        try {
            check("早上好。".equals(mt.translate("Good morning.")), "Greeting repeated");
            check("下雨了".equals(mt.translate("It is raining.")), "Weather phrase repeated");
            String meeting = mt.translate("The meeting starts at nine thirty tomorrow morning.");
            check(meeting != null && meeting.contains("明") && meeting.contains("9"),
                    "Meeting day or hour missing");
            StringBuilder passage = new StringBuilder();
            for (int i = 0; i < 5; i++) {
                passage.append("The train leaves tomorrow morning. Please arrive at the station early. ")
                        .append("Bring your ticket and keep it with you. ");
            }
            passage.append("The last ticket costs fifty dollars.");
            String longResult = mt.translate(passage.toString());
            check(longResult != null && longResult.contains("火车") && longResult.contains("50美元"),
                    "Beginning or end of long passage missing");
        } finally {
            mt.close();
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
