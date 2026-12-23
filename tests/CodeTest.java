package dev.clipbridge;

/** Made-up messages in the style of real ones, with the code each should give (null = no code). */
public class CodeTest {
    static final String[][] CASES = {
        {"Your verification code is 482913", "482913"},
        {"G-519204 is your Google verification code.", "519204"},
        {"123-456 is your login code. Don't share this code with anyone.", "123456"},
        {"Your WhatsApp code: 604-118\nDon't share this code", "604118"},
        {"Use OTP 7741 to log in. Valid for 5 minutes. Never share your OTP.", "7741"},
        {"Your bKash verification code is 902817. Never share your PIN or OTP with anyone. Helpline 16247", "902817"},
        {"OTP for payment of Tk 2500 at DARAZ with card ending 4412 is 338201. Do not share your OTP.", "338201"},
        {"BDT 12500 purchase on card 1234. Use code 556677 to approve.", "556677"},
        {"আপনার ওটিপি ৪৮২৯১৩। কারো সাথে শেয়ার করবেন না।", "482913"},
        {"আপনার যাচাইকরণ কোড 551200, মেয়াদ ৫ মিনিট", "551200"},
        {"Your Apple ID Code is: 730164. Don't share it with anyone.\n@apple.com #730164 %apple.com", "730164"},
        {"Tu código es 48213", "48213"},
        {"Your login code is AB12C9", "AB12C9"},
        {"On 23 Dec 2026 your one-time PIN is 6402", "6402"},
        {"Cash Out Tk 5000 to 01712345678 successful. Fee Tk 92.50. Balance Tk 1,204.10. TrxID CLN8A7K2QX at 23/12/2026 14:05. Never share your PIN.", null},
        {"Your account 12345678 was credited BDT 7000. Do not share your PIN or OTP with anyone.", null},
        {"Get 50% off! Use promo code SAVE5000 before 31 Dec 2026", null},
        {"Sale today, code: SAVE50", null},
        {"Hi, are we meeting at 1830 tomorrow?", null},
        {"Call me on 01812345678", null},
        {"আপনার একাউন্টে 5000 টাকা জমা হয়েছে। পিন কারো সাথে শেয়ার করবেন না।", null},
        {"", null},
    };

    public static void main(String[] a) {
        int failed = 0;
        for (String[] c : CASES) {
            String got = LoginCode.find(c[0]);
            if (java.util.Objects.equals(got, c[1])) continue;
            failed++;
            System.out.println("FAIL expected " + c[1] + ", got " + got + ": " + c[0]);
        }
        System.out.println("login codes: " + (CASES.length - failed) + " of " + CASES.length + " messages read correctly");
        System.exit(failed == 0 ? 0 : 1);
    }
}
