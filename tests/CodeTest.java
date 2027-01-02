package dev.relayapp;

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

    private static int timersRead, timersWrong;

    private static void length(String what, long got, long want) {
        timersRead++;
        if (got == want) return;
        timersWrong++;
        System.out.println("FAIL " + what + ": expected " + want + ", got " + got);
    }

    /** What Relay sees of a timer, and how long the timer should then be in all. */
    private static int timers() {
        long m = 60_000, t = 1_798_000_000_000L;
        for (String name : new String[] {"15m Timer", "Antibiotic, before food"}) {
            Lengths l = new Lengths();
            length(name + " seen after 8 s in Clock", l.of(name, 15 * m - 8000, false, t), 15 * m);
            length("again", l.of(name, 14 * m, false, t + m - 8000), 15 * m);
            length("back from Clock", l.of(name, 9 * m, false, t + 6 * m - 8000), 15 * m);
            l = Lengths.read(l.write());
            length("after a restart", l.of(name, 8 * m, false, t + 7 * m - 8000), 15 * m);
            length("paused", l.of(name, 7 * m, true, t + 8 * m - 8000), 15 * m);
            length("goes on after an hour", l.of(name, 7 * m, false, t + 68 * m), 15 * m);
            length("a minute more", l.of(name, 7 * m, false, t + 69 * m), 16 * m);
            length("paused inside Clock", l.of(name, 6 * m, false, t + 70 * m + 23_400), 16 * m);
            length("paused again", l.of(name, 5 * m, true, t + 71 * m + 23_400), 16 * m);
            length("a minute more while paused", l.of(name, 6 * m, true, t + 72 * m), 17 * m);
            length("reset and started again", l.of(name, 15 * m, false, t + 73 * m), 15 * m);
            length("the next day, seen late", l.of(name, 12 * m + 3300, false, t + 1500 * m), 15 * m);
            length("a minute more once it is over", l.of(name, m, false, t + 1530 * m), 16 * m);
        }
        Lengths two = new Lengths();
        two.of("10m Timer", 9 * m, false, t);
        two.of("10m Timer", 4 * m + 700, false, t);
        length("a minute more for one of two", two.of("10m Timer", 5 * m + 700, false, t), 11 * m);
        length("the other of the two", two.of("10m Timer", 8 * m, false, t + m), 10 * m);
        length("its name says it", Lengths.named("1h 5m Timer"), 65 * m);
        length("in seconds", Lengths.named("45s Timer"), 45_000);
        length("only a name", Lengths.named("Egg Timer"), 0);
        length("no length at all", Lengths.named(" Timer"), 0);
        length("nothing kept", Lengths.read("").of("90s Timer", 88_000, false, t), 90_000);
        System.out.println("timers: " + (timersRead - timersWrong) + " of " + timersRead + " lengths right");
        return timersWrong;
    }

    /** What Maps and the delivery apps write, and what should be read from it. */
    private static int trips() {
        String[][] all = {
            {Trip.distance("60 m · Turn right onto Road No 1"), "60 m"},
            {Trip.distance("1.2\u00a0km · Keep left"), "1.2 km"},
            {Trip.distance("500 ft"), "500 ft"},
            {Trip.distance("Head toward Road No 1"), null},
            {Trip.distance("Arrives in 12 min"), null},
            {Trip.distance(null), null},
            {"" + Trip.metres("1,5 km"), "1500.0"},
            {"" + Trip.metres("Road No 1"), "-1.0"},
            {Trip.minutes("Your food arrives in 12 mins"), "12 min"},
            {Trip.minutes("Arriving in 10-15 min"), "10\u201315 min"},
            {Trip.minutes("1 hr 5 min"), "1 h 5 min"},
            {Trip.minutes("Order 4412 is being prepared"), null},
            {Trip.minutes("Minimum 5 minimarts"), null},
            {String.join("|", Trip.direction("60 m · Turn right onto Road No 1")), "Turn right|Road No 1"},
            {String.join("|", Trip.direction("1.2 km · Keep left to stay on Airport Rd")), "Keep left|Airport Rd"},
            {String.join("|", Trip.direction("Head toward Road No 1")), "Head toward Road No 1|null"},
            {Trip.clock("Arrive 9:07\u202fAM"), "9:07\u202fAM"},
            {"" + Trip.until("9:07 AM", 8 * 60 + 55), "12"},
            {"" + Trip.until("12:10 AM", 23 * 60 + 50), "20"},
            {"" + Trip.until("1:05 PM", 12 * 60), "65"},
            {"" + Trip.until("18:42", 18 * 60 + 30), "12"},
            {"" + Trip.until(null, 5), "-1"},
            {Trip.length(5320), "5.3 km"}, {Trip.length(948), "950 m"}, {Trip.length(960), "1.0 km"}, {Trip.length(12300), "12 km"},
            {Trip.time(12), "12 min"}, {Trip.time(65), "1 h 5 min"}, {Trip.time(120), "2 h"},
        };
        int failed = 0;
        for (String[] c : all) if (!java.util.Objects.equals(c[0], c[1])) {
            failed++;
            System.out.println("FAIL expected " + c[1] + ", got " + c[0]);
        }
        System.out.println("directions and deliveries: " + (all.length - failed) + " of " + all.length + " read correctly");
        return failed;
    }

    /** What was copied, and what it should open; null for ordinary text. */
    /** What phones say about their camera, at 411 dp: the place, the other place, the name; and where the ring must go, in pixels. */
    private static int cameras() {
        String[][] all = {
            // The camera itself: Pixel 8a, 9 Pro Fold inside, 5a, OnePlus 13, and an emulated corner.
            {"1080", "m 573.22,68.71 a 33.72,33.72 0 0 0 -67.43,0 33.72,33.72 0 0 0 67.43,0 z", "m 586.22,68.71 a 46.72,46.22 0 0 0 -93.43,0 46.22,46.22 0 0 0 93.43,0 z", "akita", "540 69 34"},
            {"2076", "m 2027,80 a 39.5,39.5 0 0 0 -79,0 39.5,39.5 0 0 0 79,0 z", null, "comet", "1988 80 40"},
            {"1080", "M 41.5,73 a 32,32 0 1 0 64,0 a 32,32 0 1 0 -64,0 Z", null, "barbet", "74 73 32"},
            {"1080", "M 128,83 A 44,44 0 0 1 84,127 44,44 0 0 1 40,83 44,44 0 0 1 84,39 44,44 0 0 1 128,83 Z", null, "", "84 83 44"},
            // A box around it: from its end, with the help of the list, and with the help of the other place.
            {"1080", "M 503,0 L 503,111 L 577,111 L 577,0 Z", null, "", "540 74 37"},
            {"1264", "M 592,0 L 592,115 L 672,115 L 672,0 Z", null, "nobody knows", "632 75 40"},
            {"1264", "M 592,0 L 592,115 L 672,115 L 672,0 Z", null, "astonc", "632 79 35"},
            {"1080", "M 507,0 L 507,93 L 573,93 L 573,0 Z", "M 499,52 a 41,41 0 1 0 82,0 41,41 0 1 0 -82,0 Z", "", "540 52 33"},
            // Redmi Note 10 Pro, which has no other place; and a phone with both, where the list says better how small the camera is.
            {"1080", "M 503,0 L 503,93 L 577,93 L 577,0 Z", "", "sweet", "540 52 25"},
            {"1080", "M 507,0 L 507,93 L 573,93 L 573,0 Z", "M 499,52 a 41,41 0 1 0 82,0 41,41 0 1 0 -82,0 Z", "sweet", "540 52 25"},
            // Another phone's camera in the other place, which would not fit into the box.
            {"1080", "M 505,0 L 505,90 L 575,90 L 575,0 Z", "M 483,72 a 57,57 0 1 0 114,0 57,57 0 1 0 -114,0 Z", "", "540 55 35"},
            // A box in a corner, on either side.
            {"1080", "M 0,0 L 0,102 L 132,102 L 132,0 Z", null, "", "99 69 33"},
            {"1080", "M 948,0 L 948,102 L 1080,102 L 1080,0 Z", null, "", "981 69 33"},
            // A drop at the edge; a wide notch, which the ring goes under; two cameras; and nothing at all.
            {"1080", "M 440,0 C 480,0 490,80 540,80 C 590,80 600,0 640,0 Z", null, "", "540 40 40"},
            {"1080", "M 270,0 L 270,88 L 810,88 L 810,0 Z", null, "", "540 128 33 below"},
            {"1080", "M 103.5 33 L 220.5 33 A 38.5 38.5 0 0 1 220.5 110 L 103.5 110 A 38.5 38.5 0 0 1 103.5 33 Z", null, "", "540 68 37"},
            {"1080", "M 0,0 L 0,108 L 257,108 L 257,0 Z", null, "", "540 68 37"},
            {"1080", "", null, "", "540 68 37"},
        };
        int failed = 0;
        for (String[] t : all) {
            float width = Float.parseFloat(t[0]), dp = Math.min(width, 1280) / 411;
            Hole h = Hole.find(Hole.outlines(t[1]), width, width, dp, t[2], t[3]);
            String is = Math.round(h.x()) + " " + Math.round(h.y()) + " " + Math.round(h.r()) + (h.below() ? " below" : "");
            if (is.equals(t[4])) continue;
            failed++;
            System.out.println("FAIL camera: " + t[1] + " -> " + is + ", not " + t[4]);
        }
        // The same phone at a lower resolution, where the other place still has the full one.
        Hole h = Hole.find(Hole.outlines("M 338,0 L 338,62 L 382,62 L 382,0 Z"), 720, 1080, 720 / 411f, "M 499,52 a 41,41 0 1 0 82,0 41,41 0 1 0 -82,0 Z");
        if (Math.round(h.x()) != 360 || Math.round(h.y()) != 35) {
            failed++;
            System.out.println("FAIL camera at a lower resolution: " + h);
        }
        System.out.println((failed == 0 ? "ok" : failed + " FAILED") + "  where the camera is, on " + (all.length + 1) + " phones");
        return failed;
    }

    private static int copies() {
        String[][] all = {
            {"https://www.youtube.com/watch?v=abc&t=5", "LINK|youtube.com/watch|https://www.youtube.com/watch?v=abc&t=5"},
            {" https://example.org/a/b/\n", "LINK|example.org/a/b|https://example.org/a/b/"},
            {"HTTPS://Example.com", "LINK|Example.com|https://Example.com"},
            {"www.prothomalo.com", "LINK|prothomalo.com|https://www.prothomalo.com"},
            {"daraz.com.bd/deals", "LINK|daraz.com.bd/deals|https://daraz.com.bd/deals"},
            {"http://192.168.0.1/admin", "LINK|192.168.0.1/admin|http://192.168.0.1/admin"},
            {"http://localhost:3000", null}, {"http://127.0.0.1:8080/x", null}, {"https://me:secret@example.com", null},
            {"main.swift", null}, {"README.md", null}, {"java.util.regex", null}, {"file:///etc/hosts", null}, {"javascript:alert(1)", null},
            {"name@example.com", null}, {"see https://example.com", null}, {"https://a.com https://b.com", null}, {"1.2.3", null}, {"192.168.0.1", null},
            {"01700 000000", "NUMBER|01700 000000|01700000000"}, {"01700-000000", "NUMBER|01700-000000|01700000000"},
            {"+880 1700-000000", "NUMBER|+880 1700-000000|+8801700000000"}, {"8801700000000", "NUMBER|8801700000000|+8801700000000"},
            {"০১৭০০০০০০০০", "NUMBER|০১৭০০০০০০০০|01700000000"}, {"tel:+15550100123", "NUMBER|+15550100123|+15550100123"},
            {"(555) 010-0123", "NUMBER|(555) 010-0123|5550100123"}, {"555-010-0123", "NUMBER|555-010-0123|5550100123"},
            {"02-55012345", "NUMBER|02-55012345|0255012345"}, {"+44 20 7946 0958", "NUMBER|+44 20 7946 0958|+442079460958"},
            {"482913", null}, {"2026-12-24", null}, {"24-12-2026", null}, {"01.02.2026 1030", null}, {"4111 1111 1111 1111", null}, {"1798000000000", null},
            {"0.123456789", null}, {"5550100123", null}, {"12,500", null}, {"+5", null}, {"978-3-16-148410-0", null}, {"0000000000", null},
            {"Road 1, Dhanmondi, Dhaka", "ADDRESS|Road 1, Dhanmondi, Dhaka|Road 1, Dhanmondi, Dhaka"},
            {"House 12, Road No. 5\nSector 7\nUttara, Dhaka 1240", "ADDRESS|House 12, Road No. 5, Sector 7, Uttara, Dhaka 1240|House 12, Road No. 5, Sector 7, Uttara, Dhaka 1240"},
            {"বাসা ১২, রোড ৫, ধানমন্ডি, ঢাকা", "ADDRESS|বাসা ১২, রোড ৫, ধানমন্ডি, ঢাকা|বাসা ১২, রোড ৫, ধানমন্ডি, ঢাকা"},
            {"1600 Amphitheatre Parkway, Mountain View, CA 94043", "ADDRESS|1600 Amphitheatre Parkway, Mountain View, CA 94043|1600 Amphitheatre Parkway, Mountain View, CA 94043"},
            {"221B Baker Street, London NW1 6XE", "ADDRESS|221B Baker Street, London NW1 6XE|221B Baker Street, London NW1 6XE"},
            {"10 Downing Street\nLondon", "ADDRESS|10 Downing Street, London|10 Downing Street, London"},
            {"Nikunja,Sector-20,Uttara , Dhaka 1240", "ADDRESS|Nikunja, Sector-20, Uttara, Dhaka 1240|Nikunja, Sector-20, Uttara, Dhaka 1240"},
            {"Registered Address: Nikunja,Sector-20,Uttara ,\nDhaka 1240", "ADDRESS|Nikunja, Sector-20, Uttara, Dhaka 1240|Nikunja, Sector-20, Uttara, Dhaka 1240"},
            {"house 12, road 5, dhanmondi, dhaka", "ADDRESS|house 12, road 5, dhanmondi, dhaka|house 12, road 5, dhanmondi, dhaka"},
            {"House#12 Road#5 Sector#7 Uttara Dhaka-1230", "ADDRESS|House#12 Road#5 Sector#7 Uttara Dhaka-1230|House#12 Road#5 Sector#7 Uttara Dhaka-1230"},
            {"H-12, R-5, Block C, Banani", "ADDRESS|H-12, R-5, Block C, Banani|H-12, R-5, Block C, Banani"},
            {"Mirpur 10, Dhaka", "ADDRESS|Mirpur 10, Dhaka|Mirpur 10, Dhaka"},
            {"Sector-20, Uttara", "ADDRESS|Sector-20, Uttara|Sector-20, Uttara"},
            {"Uttara, Dhaka", "ADDRESS|Uttara, Dhaka|Uttara, Dhaka"},
            {"Flat 4B, House 12/A, Road 5, Bashundhara R/A, Dhaka 1229", "ADDRESS|Flat 4B, House 12/A, Road 5, Bashundhara R/A, Dhaka 1229|Flat 4B, House 12/A, Road 5, Bashundhara R/A, Dhaka 1229"},
            {"Plot 15, Block B, Bashundhara, Dhaka", "ADDRESS|Plot 15, Block B, Bashundhara, Dhaka|Plot 15, Block B, Bashundhara, Dhaka"},
            {"Shop 12, Level 3, Bashundhara City, Panthapath, Dhaka", "ADDRESS|Shop 12, Level 3, Bashundhara City, Panthapath, Dhaka|Shop 12, Level 3, Bashundhara City, Panthapath, Dhaka"},
            {"12/A Station Road, Chittagong", "ADDRESS|12/A Station Road, Chittagong|12/A Station Road, Chittagong"},
            {"5th Floor, Agrabad, Chattogram", "ADDRESS|5th Floor, Agrabad, Chattogram|5th Floor, Agrabad, Chattogram"},
            {"সেক্টর-১৬, উত্তরা, ঢাকা ১২৩০", "ADDRESS|সেক্টর-১৬, উত্তরা, ঢাকা ১২৩০|সেক্টর-১৬, উত্তরা, ঢাকা ১২৩০"},
            {"দিয়াবাড়ি, সেক্টর ১৬, উত্তরা, ঢাকা", "ADDRESS|দিয়াবাড়ি, সেক্টর ১৬, উত্তরা, ঢাকা|দিয়াবাড়ি, সেক্টর ১৬, উত্তরা, ঢাকা"},
            {"ঠিকানা: মিরপুর ১০, ঢাকা", "ADDRESS|মিরপুর ১০, ঢাকা|মিরপুর ১০, ঢাকা"},
            {"350 Fifth Avenue, New York, NY 10118", "ADDRESS|350 Fifth Avenue, New York, NY 10118|350 Fifth Avenue, New York, NY 10118"},
            {"Hauptstraße 5, 10115 Berlin", "ADDRESS|Hauptstraße 5, 10115 Berlin|Hauptstraße 5, 10115 Berlin"},
            {"Dhaka", null},
            {"Dhaka 2026", null},
            {"Dhaka University Admission 2026", null},
            {"Rangpur Riders vs Sylhet Strikers, Mirpur", null},
            {"Uttara Branch, Dhaka opens at 9", null},
            {"Level 3, Unit 5", null},
            {"Flat 50% off, Dhaka", null},
            {"Dhaka weather 28, Uttara rain tomorrow", null},
            {"I live in Uttara, Dhaka with my family", null},
            {"Block 3, Section 5", null},
            {"Chapter 5, Section 2, Dhaka", null},
            {"Company Name: Example\nContact Number: 12", null},
            {"Meet me at 5 on the road, Rafi", null}, {"I walked 5 miles down the road, London was quiet", null},
            {"Block 3, line 5", null}, {"Road 5", null}, {"Dhaka, Bangladesh", null}, {"Chapter 5, The Long Road, London", null},
            {"Is it House 12, Road 5, Dhanmondi?", null}, {"int road = 5, House;", null}, {"Just an ordinary sentence.", null}, {"", null}, {null, null},
        };
        int failed = 0;
        for (String[] c : all) {
            Copied k = Copied.of(c[0]);
            String got = k == null ? null : k.kind() + "|" + k.title() + "|" + k.value();
            if (java.util.Objects.equals(got, c[1])) continue;
            failed++;
            System.out.println("FAIL expected " + c[1] + ", got " + got + ": " + c[0]);
        }
        String[][] inside = {
            {"01700 000000", "01700000000"}, {"https://example.org/a", "https://example.org/a"},
            {"Call me on 01812345678 after 5", "01812345678"}, {"Contact: +880 1700-000000 (Rafi)", "+8801700000000"},
            {"যোগাযোগ করুন ০১৭০০০০০০০০।", "01700000000"}, {"বাসা ভাড়া ১৫,০০০ টাকা, ফোন: ০১৭০০-০০০০০০", "01700000000"},
            {"Hotline 09610000000, 24/7", "09610000000"}, {"01700000000, 01800000000", "01700000000"}, {"New price Tk 12500\nInbox or 8801700000000", "+8801700000000"},
            {"Look at this: https://example.org/a?b=1. Nice!", "https://example.org/a?b=1"}, {"(https://example.org)", "https://example.org"},
            {"See you there!\nAddress: House 12, Road 5, Dhanmondi, Dhaka\nBring food", "House 12, Road 5, Dhanmondi, Dhaka"},
            {"Company Name: Example\nRegistered Address: Nikunja,Sector-20,Uttara ,\nDhaka 1240\nEmail Address: info@example.com", "Nikunja, Sector-20, Uttara, Dhaka 1240"},
            {"Our shop is at House 12, Road 5, Dhanmondi, Dhaka. Come and see us!", "House 12, Road 5, Dhanmondi, Dhaka"},
            {"We moved to Sector-20, Uttara, Dhaka 1240 last week", "Sector-20, Uttara, Dhaka 1240"},
            {"Address:\nHouse 12, Road 5\nDhanmondi\nDhaka 1205\nOpen all day", "House 12, Road 5, Dhanmondi, Dhaka 1205"},
            {"আমাদের দোকান বাসা ১২, রোড ৫, ধানমন্ডি, ঢাকা। চলে আসুন!", "বাসা ১২, রোড ৫, ধানমন্ডি, ঢাকা"},
            {"This website is managed by the team of Example. The team oversees orders, and policy.", null},
            {"Your bKash verification code is 902817. Helpline 16247", null}, {"Order 20261224001700, thanks", null}, {"TrxID CLN8A7K2QX01712345678", null},
            {"card 4111 0170 0000 0000 1111", null}, {"photo_01700000000_1.jpg", null}, {"Tk 1,204.10 on 24/12/2026", null}, {"See you at 5, bring 12 eggs", null},
            {"id=01700000000", null}, {"", null}, {null, null},
        };
        for (String[] c : inside) {
            Copied k = Copied.in(c[0]);
            String got = k == null ? null : k.value();
            if (java.util.Objects.equals(got, c[1])) continue;
            failed++;
            System.out.println("FAIL expected " + c[1] + ", got " + got + " in: " + c[0]);
        }
        // Long text that is nearly one of these must not keep the phone busy.
        long t = System.nanoTime();
        for (String s : new String[] {"a.".repeat(1900), "0-".repeat(14), "House 1 ".repeat(24), "Aa ".repeat(66), "1 A ".repeat(49), "x".repeat(500_000), "01700 ".repeat(600), "+1 (".repeat(900), "a b c: ".repeat(500), "Dhaka ".repeat(39) + "!", "House 1 Uttara Dhaka ".repeat(11) + "x", "Road 1, ".repeat(120) + "x", "Dhaka\nUttara\n".repeat(280)}) Copied.in(s);
        long ms = (System.nanoTime() - t) / 1_000_000;
        if (ms > 300) {
            failed++;
            System.out.println("FAIL slow: " + ms + " ms");
        }
        System.out.println("links, numbers and addresses: " + (failed == 0 ? "all " + (all.length + inside.length) + " copies read correctly" : failed + " wrong"));
        return failed;
    }

    /** The phone's card on its way out of the camera and back: in one piece or two, never as far as the edges of the screen, and without a jump. */
    private static int drops() {
        int failed = 0, pictures = 0;
        for (float dp : new float[] {2, 2.625f, 3.5f}) for (int high : new int[] {94, 133, 320}) for (int pulled : new int[] {0, -40, -400, 14}) for (boolean leaves : new boolean[] {false, true}) {
            Drop d = new Drop(dp);
            d.cameraY = 26 * dp;
            d.cameraR = 13 * dp;
            d.top = 50 * dp;
            d.high = high * dp / 2;
            d.half = 197.5f * dp;
            d.corner = Math.min(d.high, 47 * dp);
            d.pulled = pulled * dp;
            d.leaves = leaves;
            float last = Float.NaN;
            for (d.time = 0; d.time <= (leaves ? Drop.GOES : Drop.COMES); d.time += 1 / 120f) {
                float[] b = {0, 0, Float.MAX_VALUE, -Float.MAX_VALUE, 0}; // widest, how many pieces, from, until, what is no number
                d.outline(new Drop.Line() {
                    @Override public void from(float x, float y) {
                        b[1]++;
                        to(x, y);
                    }

                    @Override public void to(float x, float y) {
                        if (Float.isNaN(x + y)) b[4]++;
                        b[0] = Math.max(b[0], Math.abs(x));
                        b[2] = Math.min(b[2], y);
                        b[3] = Math.max(b[3], y);
                    }

                    @Override public void close() {}
                });
                pictures++;
                String bad = b[1] < 1 || b[1] > 2 ? b[1] + " pieces" : b[4] > 0 ? "no numbers" : b[0] > 205 * dp ? "too wide: " + b[0] / dp
                        : leaves && d.middle() > last + 0.01f ? "goes down again" : !Float.isNaN(last) && Math.abs(d.middle() - last) > (pulled == 0 && high < 320 ? 9 : 40) * dp ? "jumps" : null;
                last = d.middle();
                if (bad == null) continue;
                failed++;
                System.out.println("FAIL drop, " + (leaves ? "going" : "coming") + " at " + d.time + " s, " + high + " high, pulled " + pulled + ": " + bad);
                break;
            }
            // Where it ends: open and at its place, or as small as it began and in the camera.
            d.time = leaves ? Drop.GOES : Drop.COMES;
            if (leaves ? Math.abs(d.middle() - d.cameraY) > 0.1f || d.tall() > d.cameraR || d.side() > 0 : Math.abs(d.tall() - d.high) > 0.1f || Math.abs(d.side() + d.corner - d.half) > 0.5f * dp) {
                failed++;
                System.out.println("FAIL drop ends at " + d.middle() + ", " + d.tall() + " high, " + d.side() + " wide");
            }
        }
        System.out.println((failed == 0 ? "ok" : failed + " FAILED") + "  the drop out of the phone’s camera, in " + pictures + " pictures");
        return failed;
    }

    public static void main(String[] a) {
        int failed = 0;
        for (String[] c : CASES) {
            String got = LoginCode.find(c[0]);
            if (java.util.Objects.equals(got, c[1])) continue;
            failed++;
            System.out.println("FAIL expected " + c[1] + ", got " + got + ": " + c[0]);
        }
        System.out.println("login codes: " + (CASES.length - failed) + " of " + CASES.length + " messages read correctly");
        failed += trips();
        failed += timers();
        failed += copies();
        failed += cameras();
        failed += drops();
        System.exit(failed == 0 ? 0 : 1);
    }
}
