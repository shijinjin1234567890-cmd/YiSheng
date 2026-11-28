import com.yisheng.mt.Translator;

import java.io.File;

public class MtTest {
    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "deps/mt");
        int beam = args.length > 1 ? Integer.parseInt(args[1]) : 4;
        Translator tr = new Translator(dir, 4, beam);
        String[] tests = {
                "the mountain climbers are missing on the mountain",
                "we need to leave the building immediately",
                "i have been waiting for you for two hours",
                "could you please turn down the volume",
                "the government announced a new policy on monday",
                "he is not only smart but also very hardworking",
                "she works as a nurse in a local hospital",
                "the train will arrive in ten minutes",
                "thank you for your help i really appreciate it",
                "this is the best movie i have ever seen"
        };
        long total = 0;
        for (String s : tests) {
            long t0 = System.currentTimeMillis();
            String zh = tr.translate(s);
            long dt = System.currentTimeMillis() - t0;
            total += dt;
            System.out.println("[" + dt + "ms] " + s);
            System.out.println("    -> " + zh);
        }
        System.out.println("平均 " + (total / tests.length) + "ms");
        tr.close();
    }
}
