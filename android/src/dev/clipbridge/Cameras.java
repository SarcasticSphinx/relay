package dev.clipbridge;

import java.util.Locale;

/**
 * Where the front camera is on phones from 2020 on, for those that only tell Android about a box around it. From what
 * LineageOS and others have published for these phones. x, y and the radius are in thousandths of the screen's width.
 */
final class Cameras {
    private static final String ALL = """
            68.1 67.6 29.6 barbet
            71.3 71.3 37 bramble
            75 71.3 37 redfin
            76.6 76.9 39.6 sunfish
            78.7 55.6 32.4 denver XT2131-1
            83.3 55.6 27.8 apollon M2007J3SC M2007J3SG M2007J3SY
            91.7 63 29.6 lisa 2107119DC 2109119DG 2109119DI renoir M2101K9C M2101K9G M2101K9R
            91.7 63.4 31.5 dre DE2117 instantnoodle IN2010 IN2011 IN2013 IN2015 IN2017 lemonades LE2100 LE2101 martini MT2110 MT2111 oscar RMX3471 RMX3472 oscaro CPH2381 CPH2409
            93.5 63.9 37 billie BE2025 BE2026 BE2028 BE2029
            96.8 66.2 29.2 gunnar CPH2459
            106.6 55.2 28.8 instantnoodlep IN2020 IN2021 IN2023 IN2025
            106.9 57.6 29.9 lemonadep LE2120 LE2121 LE2123 LE2125 LE2127 salami CPH2447 CPH2449 CPH2451 PHB110
            106.9 63.4 24.3 spacewar A063
            114.9 68.1 26.7 mars M2102K1AC
            115.3 68.8 26.4 venus M2011K2C M2011K2G
            121.3 71.3 33.3 sake I006D ZS590KS
            123.1 53.7 28.7 cmi M2001J1G thyme M2102J2SC umi M2001J2G M2001J2I
            499.3 50 29.2 raven
            499.5 63.6 31.2 akita
            499.5 79.6 38.9 frankel
            499.5 80.1 38.9 tokay
            499.6 74.4 35.7 mustang
            499.8 60.9 33.6 shiba
            500 43.1 29.6 otter
            500 43.8 29.2 vermeer 23113RKC6C 23113RKC6G
            500 44.4 29.2 nuwa 2210132C 2210132G
            500 47.2 26.4 thor 2203121C unicorn 2206122SC zeus 2201122C 2201122G
            500 47.9 22.7 haydn M2012K11C M2012K11G M2012K11I sweet M2101K6G M2101K6I M2101K6P M2101K6R
            500 48.1 24.1 alioth M2012K11AC M2012K11AG M2012K11AI munch 22021211RC 22021211RG 22021211RI
            500 48.6 35.5 fp5
            500 50 27.8 cupid 2201123C 2201123G mayfly 2206123SC
            500 50 29.9 cheetah
            500 52.3 30.6 a55x SM-A556B SM-A556B/DS SM-A556E SM-A556E/DS
            500 52.8 28.2 ingot pyrite
            500 53.7 28.2 hawao XT2233-1 XT2233-2
            500 55.6 25.9 a53x SM-A5360 SM-A536B SM-A536B/DS SM-A536E SM-A536E/DS SM-A536N
            500 55.6 27.8 r8q SM-G780G SM-G780G/DS SM-G7810 SM-G781B SM-G781B/DS SM-G781N r8s SM-G780F SM-G780F/DS
            500 55.6 28.5 waffle CPH2573 CPH2581 CPH2583 PJD110
            500 55.6 29.2 dodge CPH2649 CPH2653 CPH2655 PJZ110
            500 55.8 32.2 husky
            500 57.3 34.1 fp6
            500 57.4 31.5 benz CPH2613 larry CPH2465 CPH2467 CPH2513 luigi RMX3660 RMX3661
            500 58.3 29.6 rhode XT2221-1 XT2221-2
            500 58.3 30.6 bangkk XT2347-1 XT2347-2
            500 58.5 33.2 pista RMX5010
            500 59.3 30.6 oriole
            500 59.3 31.5 fuxi 2211133C 2211133G
            500 59.7 27.4 avalon CPH2661 CPH2663
            500 59.7 28.2 audi PJF110
            500 60.1 28.5 bale RMX3852
            500 60.2 33.8 devon XT2235-1 XT2235-2 XT2235-3 dubai XT2203-1 xpeng XT2175-1 XT2175-2
            500 61.1 30.6 bluejay lynx
            500 61.1 34.7 fogos XT2363-1 XT2363-2 XT2363-3 XT2363-4 XT2363-5 XT2363-8 XT2363-9
            500 62.5 27.7 aston CPH2585 CPH2609 CPH2611 astonc PJE110 giulia CPH2645 CPH2647 CPH2691 giuliac PKG110 hummer PKR110
            500 62.9 31.4 lexus CPH2707 CPH2709
            500 63 31.5 panther
            500 63.3 33.2 piloti RMX5090
            500 64.8 32.4 genevn XT2315-1 XT2315-4 XT2315-5
            500 65.3 32.2 infiniti CPH2745 CPH2747 CPH2749 PLK110
            500 66.7 37.5 fogo XT2417-1
            500 69.1 31.2 fairlady PLZ110
            500 74 35 komodo
            500 79.6 38.4 stallion tegu
            500 79.7 38.3 blazer caiman
            500.2 57.6 27.1 pong A065 AIN065
            """;

    /** Null for a phone that is not in the list. The names are the ones the phone has for itself, like akita or CPH2423. */
    static float[] of(String... names) {
        for (String line : ALL.split("\n")) {
            String[] w = line.trim().split(" ");
            for (int i = 3; i < w.length; i++)
                for (String n : names)
                    if (n != null && n.toLowerCase(Locale.ROOT).equals(w[i].toLowerCase(Locale.ROOT)))
                        return new float[] {Float.parseFloat(w[0]), Float.parseFloat(w[1]), Float.parseFloat(w[2]), 1};
        }
        return null;
    }
}
