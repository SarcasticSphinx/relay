package dev.relayapp;
import java.util.*;
/** What Keyless learns, and how it writes Bangla in English letters: java KeylessTest folder-of-the-lists. */
public class KeylessTest {
    static int bad = 0;
    static void is(Object a, Object b, String what) { if (!Objects.equals(a, b)) { bad++; System.out.println("WRONG " + what + ": " + a + " instead of " + b); } }
    static Learned l() { return new Learned(new HashSet<>(List.of("কাল", "the", "there", "their", "ভালো", "kal", "call", "office"))); }
    /** The middle one of all syllables and of all gaps. */
    static float[] moves(int loud) {
        Loudness l = new Loudness();
        Random r = new Random(1);
        int step = 16000 / Loudness.RATE;
        List<Float> in = new ArrayList<>(), between = new ArrayList<>();
        for (int i = 0; i < 6 * Loudness.RATE; i++) {
            short[] s = new short[step];
            boolean on = i % 12 < 8;
            for (int k = 0; k < step; k++) s[k] = (short) (r.nextGaussian() * 8 + (on ? loud * Math.sin((i * step + k) * 0.08) : 0));
            (on ? in : between).add(l.of(s, 0, step));
        }
        Collections.sort(in);
        Collections.sort(between);
        return new float[] {in.get(in.size() / 2), between.get(between.size() / 2)};
    }
    static String d(Details d, String s) { return d.fill(d.mark(s)); }
    /** Somebody whose words are heard wrongly at times, and what the library finds then: near 0 for what was said, and about -10 for anything else. */
    static final class Voice implements Learned.Sound {
        String[] says;
        double said = -1, other = -10;
        int asked;
        List<String> ways;
        @Override public double fit(Learned.Said from, Learned.Said until, List<String> words) {
            asked++;
            ways = words;
            for (String w : words) if (w.equalsIgnoreCase(says[(int) from.from()])) return said;
            return other;
        }
        /** What is written when `heard` is heard and `is` was said; - for the second of two words that are one. */
        String hears(Learned l, String heard, String is) {
            says = is.split(" ");
            List<Learned.Said> all = new ArrayList<>();
            for (String w : heard.split(" ")) all.add(new Learned.Said(w, all.size(), all.size() + 1, !Names.bangla(heard)));
            l.said.addAll(l.hear(all, this));
            return l.write(l.roman == null ? heard : l.roman.text(heard));
        }
        List<String> right(Learned l, String typed, String field) {
            List<Learned.Change> all = l.changes(typed, field);
            l.judge(all, this);
            return l.learn(all);
        }
    }
    static Learned real(String lists, boolean roman) throws Exception {
        Learned l = new Learned(new HashSet<>(List.of(new String(list(lists, "everyday"), java.nio.charset.StandardCharsets.UTF_8).split("\n"))));
        l.english = new Words(list(lists, "words"));
        if (roman) l.roman = new Roman(list(lists, "roman"), list(lists, "letters"), list(lists, "english"));
        return l;
    }
    /** The user says both words, and each has to be written where it was said. */
    static void said(String lists) throws Exception {
        Learned l = real(lists, false); Voice v = new Voice();
        String[] all = new String(list(lists, "words"), "UTF-8").split("\n"); for (String w : new String[] {all[0], all[all.length - 1], "granular", "sonnet"}) is(l.english.has(w), true, w); for (String w : new String[] {"", "granu", "grenola", "zzzzz", "versal"}) is(l.english.has(w), false, w);
        is(v.hears(l, "I use cloud now.", "I use Claude now"), "I use cloud now.", "not known yet"); is(v.asked, 0, "nothing to ask");
        is(v.right(l, "I use cloud now.", "I use Claude now."), List.of("Claude"), "put right once");
        is(v.hears(l, "I use cloud now.", "I use Claude now"), "I use Claude now.", "said again");
        is(v.hears(l, "I use cloud now.", "I use cloud now"), "I use cloud now.", "the other one was said");
        is(v.hears(l, "This cloud is not my cloud, Cloud.", "this cloud is not my Claude cloud"), "This cloud is not my Claude, Cloud.", "both in one sentence");
        is(v.hears(l, "I use Claude now.", "I use Claude now"), "I use Claude now.", "heard right");
        // Another word, and not the one that was said.
        l = real(lists, false); v.hears(l, "The boat starts.", "the boat starts"); is(v.right(l, "The boat starts.", "The both starts."), List.of(), "changed their mind"); is(l.words.size() + l.once.size(), 0, "nothing kept of that");
        // Of two words each can have been meant, so that takes two times, and then the other one has to fit about as well.
        for (int i = 0; i < 2; i++) { v.hears(l, "It gases a lot.", "it guesses a lot"); is(v.right(l, "It gases a lot.", "It guesses a lot."), i == 0 ? List.of() : List.of("guesses"), "two words " + i); is(l.once, i == 0 ? List.of("guesses") : List.of(), "once more " + i); is(v.hears(l, "In gases it gases", "in gases it guesses"), i == 0 ? "In gases it gases" : "In gases it guesses", "each in its place " + i); }
        v.said = -2.5; is(v.hears(l, "it gases", "it guesses"), "it gases", "fits worse"); v.said = -1;
        // One word with two endings is nothing to learn.
        l = real(lists, false); v.hears(l, "The meeting starts.", "the meetings starts"); is(v.right(l, "The meeting starts.", "The meetings starts."), List.of(), "only another ending"); is(l.words.size() + l.once.size(), 0, "nothing kept of that either");
        // Where the user leaves what was heard, it was meant, and that counts as well.
        l = real(lists, false); v.said = -6; v.other = -8; for (int i = 0; i < 2; i++) { v.hears(l, "I use granular now", "I use Granola now"); v.right(l, "I use granular now", "I use Granola now"); }
        is(v.hears(l, "a granular way", "a granular way"), "a granular way", "fits worse"); is(v.right(l, "a granular way", "a granular way"), List.of(), "left"); is(l.words.get("granular").toString(), "Granola\t2\t-6.0,-6.0\t-8.0", "both are kept"); is(v.hears(l, "a granular way", "a Granola way"), "a Granola way", "and where it was said"); v.said = -1; v.other = -10;
        // A name of two words, heard as two others.
        l = real(lists, false); l.names.sure("TinyASR"); is(v.hears(l, "the tidy ASR model", "the TinyASR - model"), "the TinyASR model", "two words that sound a bit like it"); is(v.ways, List.of("TinyASR", "Tiny ASR"), "written in both ways"); is(v.hears(l, "a tidy ASR model", "a tidy ASR model"), "a tidy ASR model", "and where they were said");
        // It went in where it was wrong.
        l = real(lists, false); v.hears(l, "I use cloud now", "I use Claude now"); v.right(l, "I use cloud now", "I use Claude now");
        v.other = -2; is(v.hears(l, "I use cloud now", "I use cloud now"), "I use Claude now", "too close"); is(v.right(l, "I use Claude now", "I use cloud now"), List.of("cloud"), "put back");
        is(v.hears(l, "I use cloud now", "I use cloud now"), "I use cloud now", "not again"); is(v.hears(l, "I use cloud now", "I use Claude now"), "I use Claude now", "but still where it was said"); v.other = -10;
        // A name the model finds unlikely: the third time it is believed.
        l = real(lists, false); v.said = -12; v.other = -40; for (int i = 0; i < 3; i++) { is(v.hears(l, "the gallery app", "the Galary app"), "the gallery app", "not yet " + i); is(v.right(l, "the gallery app", "the Galary app"), i < 2 ? List.of() : List.of("Galary"), "hardly fits " + i); is(l.once, i < 2 ? List.of("Galary") : List.of(), "once more " + i); }
        is(v.hears(l, "the gallery app", "the Galary app"), "the Galary app", "from then on"); is(v.hears(l, "the gallery app", "the gallery app"), "the gallery app", "and no other one"); v.said = -1; v.other = -10;
        // Everyday words need it twice.
        l = real(lists, false); for (int i = 0; i < 2; i++) { v.hears(l, "I like there car", "I like their car"); is(v.right(l, "I like there car", "I like their car"), i == 0 ? List.of() : List.of("their"), "both everyday words " + i); }
        is(v.hears(l, "there is there car", "there is their car"), "there is their car", "each in its place");
        // What is no word was misheard, and there is nothing to ask.
        l = real(lists, false); v.hears(l, "pay with nagod now", "pay with Nagad now"); is(v.right(l, "pay with nagod now", "pay with Nagad now"), List.of("Nagad"), "misheard"); v.asked = 0;
        is(v.hears(l, "nagod or nagod", "Nagad or Nagad"), "Nagad or Nagad", "goes in each time"); is(v.asked, 0, "without asking"); is(v.hears(l, "nagod or nagot", "Nagad or Nagad"), "Nagad or Nagad", "another way to mishear it"); is(v.asked, 1, "the sound tells");
        // Two words that are one.
        l = real(lists, false); v.hears(l, "call super base now", "call Supabase - now"); is(v.right(l, "call super base now", "call Supabase now"), List.of("Supabase"), "two are one");
        is(v.hears(l, "a super base. Super base, super, base", "a Supabase - super base super base"), "a Supabase. Super base, super, base", "two where they are one"); 
        l = real(lists, false); l.words.put("super base", Learned.Right.of("Supabase\t1\t-1.0\t")); v.other = -2; is(v.hears(l, "a super base now", "a super base now"), "a Supabase now", "too close, and two"); is(v.right(l, "a Supabase now", "a super base now"), List.of("super base"), "put back as two");
        is(v.hears(l, "a super base now", "a super base now"), "a super base now", "stays two"); is(v.hears(l, "a super base now", "a Supabase - now"), "a Supabase now", "and one where it was said"); v.other = -10;
        // A name that was put in by its sound, and is not that at all.
        l = real(lists, false); l.names.sure("Mokkaloo"); is(v.hears(l, "my moka lu now", "my moka lu now"), "my Mokkaloo now", "a name by its sound"); is(v.right(l, "my Mokkaloo now", "my moka lu now"), List.of("moka lu"), "no name"); is(v.hears(l, "my moka lu now", "my moka lu now"), "my moka lu now", "left as it is");
        // Older ones have no numbers yet, and without the sound all is as it was.
        l = real(lists, false); l.words.put("cloud", Learned.Right.of("Claude\t1")); is(v.hears(l, "my cloud and cloud", "my Claude and cloud"), "my cloud and cloud", "no name yet"); l.names.sure("Claude"); is(v.hears(l, "my cloud and cloud", "my Claude and cloud"), "my Claude and cloud", "learned before"); is(l.apply("my cloud"), "my Claude", "without the sound");
        Learned.Right r = new Learned.Right("Claude", 1, List.of(), List.of(), false).again(-1.26, false).again(-3, false).wrong(-7.04); is(r.toString(), "Claude\t3\t-1.3,-3.0\t-7.0", "how it is kept"); is(Learned.Right.of(r.toString()).toString(), r.toString(), "and read"); is(Learned.Right.of("x\t1").toString(), "x\t1", "without numbers");
        // Somebody's own name, where a word was heard that sounds much like it.
        l = real(lists, false); l.names.own.add("Marien"); is(v.hears(l, "Marion and marien", "Marien and Marien"), "Marien and Marien", "the own name"); is(v.hears(l, "Marion is here", "Marion is here"), "Marion is here", "another name");
        // What is no word may be a name that was heard quite wrongly.
        l = real(lists, false); l.names.sure("Klarna"); is(v.hears(l, "pay with klano or clarna", "pay with Klarna or Klarna"), "pay with Klarna or Klarna", "never heard like that before"); is(v.hears(l, "ask klano about the corner", "ask Klano about the corner"), "ask klano about the corner", "somebody else"); is(l.apply("klano"), "klano", "only by the sound");
        // AI is a word of its own: what it was heard for once doesn't go there each time. In capital letters any word is one.
        l = real(lists, false); l.words.put("ai", Learned.Right.of("tai\t1\t-2.8\t")); is(v.hears(l, "my AI and AI", "my tai and AI"), "my AI and AI", "AI stays after one time"); l.words.put("ai", Learned.Right.of("tai\t2\t-2.8,-2.5\t")); is(v.hears(l, "my AI and AI", "my tai and AI"), "my tai and AI", "then it goes by the sound"); l.words.put("qzn", Learned.Right.of("kazen\t1")); is(v.hears(l, "my QZN and QZN", "my kazen and QZN"), "my kazen and QZN", "another one in capitals");
        // The capital letter of an ordinary word counts only when it is the user's: it mostly stood at the start of a sentence.
        l = real(lists, false); String says = v.hears(l, "Go on. Copilo it now", "Go on. copied it now"); is(says, "Go on. Copilo it now", "heard"); is(v.right(l, says, "Go on. Copied it now"), List.of("Copied"), "at the start of a sentence"); is(l.names.all.size(), 0, "no name"); is(v.hears(l, "it is copilo now", "it is copied now"), "it is copied now", "small inside"); is(v.hears(l, "Copilo now", "copied now"), "Copied now", "large at the start");
        l = real(lists, false); l.words.put("copilo", Learned.Right.of("Copied\t1")); l.names.all.put("Copied", 3); is(v.hears(l, "copied and copilo", "copied and copied"), "copied and copied", "learned wrongly before"); is(v.hears(l, "a mandy", "a Monday"), "a mandy", "nothing learned"); l.words.put("mandy", Learned.Right.of("Monday\t2")); is(v.hears(l, "a mandy", "a Monday"), "a Monday", "always large");
        l = real(lists, false); v.hears(l, "ask granola now", "- - -"); is(v.right(l, "ask granola now", "ask Granola now"), List.of("Granola"), "a capital letter by the user"); is(v.hears(l, "with granola", "- -"), "with Granola", "used"); is(v.hears(l, "with granolla", "with Granola"), "with Granola", "and for what sounds like it");
        l = real(lists, false); v.hears(l, "ask Copilo now", "- copied -"); is(v.right(l, "ask Copilo now", "ask Copied now"), List.of("Copied"), "where Keyless had set one"); is(v.hears(l, "with Copilo or copilo", "with copied or copied"), "with Copied or copied", "the same again"); is(v.hears(l, "my copied", "- -"), "my copied", "and no other"); l.words.put("copilo", Learned.Right.of("copied\t1")); is(v.hears(l, "with Copilo. Copilo", "with copied copied"), "with copied. Copied", "small by the user");
        // A rare word is a name at once, and then found by its sound.
        l = real(lists, false); v.hears(l, "ask Keelus now", "- Keyless -"); is(v.right(l, "ask Keelus now", "ask Keyless now"), List.of("Keyless"), "a rare word with a capital letter"); is(v.hears(l, "open Keelis", "- Keyless"), "open Keyless", "another way it was heard"); is(v.hears(l, "my keyless", "- -"), "my Keyless", "written as the user does");
        l = real(lists, false); for (int i = 0; i < 5; i++) l.look("x", "press Preferences or Mokkaloo now"); is(l.names.find("preferences", false), null, "a word in a headline"); is(l.names.find("mokkalo", false), "Mokkaloo", "a name that was typed often");
        // A slip of the fingers.
        l = real(lists, true); says = v.hears(l, Roman.same("কালকে আমি যাব"), "- - -"); is(v.right(l, says, says.replace("ami", "aAmi")), List.of(), "aAmi is none"); l.words.put("ami", Learned.Right.of("aAmi\t1")); is(v.hears(l, Roman.same("কালকে আমি যাব"), "- aAmi -"), says, "nor if it was learned"); is(v.right(real(lists, false), "my ebay shop", "my eBay shop"), List.of("eBay"), "but eBay is");
        // Little words that are left out again must not shift the others.
        l = real(lists, false); l.names.sure("Claude"); l.words.put("cloud", Learned.Right.of("Claude\t1")); v.says = "the the cloud and cloud".split(" "); v.says[4] = "Claude"; List<Learned.Said> w = new ArrayList<>(); for (String x : "the the cloud and cloud".split(" ")) w.add(new Learned.Said(x, w.size(), w.size() + 1, true));
        l.said.addAll(l.hear(w, v)); is(l.write("the cloud and cloud"), "the cloud and Claude", "said twice");
        // What is left out must not decide about the next sentence, and a word that is written differently must not either.
        l = real(lists, false); l.names.sure("Claude"); l.words.put("cloud", Learned.Right.of("Claude\t1")); v.says = "Claude Claude is here".split(" "); w = new ArrayList<>(); for (String x : "cloud cloud is here".split(" ")) w.add(new Learned.Said(x, w.size(), w.size() + 1, true));
        l.said.addAll(l.hear(w, v)); is(l.write("Cloud is here."), "Claude is here.", "one of two left out"); is(v.hears(l, "the cloud is grey", "the cloud is grey"), "the cloud is grey", "and not in the next one");
        v.says = "its my Claude and its my cloud".split(" "); w = new ArrayList<>(); for (String x : "its my cloud and its my cloud".split(" ")) w.add(new Learned.Said(x, w.size(), w.size() + 1, true));
        l.said.addAll(l.hear(w, v)); is(l.write("It's my cloud and its my cloud."), "It's my Claude and its my cloud.", "written differently");
        // Bangla, in its own letters and in English ones.
        l = real(lists, false); v.hears(l, "কাজটা করে রাখো", "কাজটা করে রাইখো"); is(v.right(l, "কাজটা করে রাখো", "কাজটা করে রাইখো"), List.of("রাইখো"), "Bangla as spoken");
        is(v.hears(l, "রাখো আর রাখো", "রাখো আর রাইখো"), "রাখো আর রাইখো", "each in its place");
        l = real(lists, true); String typed = v.hears(l, Roman.same("আমি কাজটা করছি"), "- - -"); v.asked = 0; is(typed, "Ami kajta korchi", "in English letters"); is(v.right(l, typed, "Ami kajta korsi"), List.of("korsi"), "the user's own spelling"); v.asked = 0;
        is(v.hears(l, Roman.same("করছি"), "-"), "Korsi", "always"); is(v.asked, 0, "as it is the same word");
        typed = v.hears(l, Roman.same("পরীক্ষা শেষ"), "- -"); v.other = -20; is(typed, "Porikkha sesh", "porikkha"); is(v.right(l, "Ekhon " + typed.toLowerCase(), "Ekhon porikka sesh"), List.of("porikka"), "a spelling that looks like another word"); v.asked = 0;
        is(v.hears(l, Roman.same("এখন পরীক্ষা শেষ"), "- - -"), "Ekhon porikka sesh", "goes in"); is(v.asked, 0, "as it is the same word"); is(v.right(l, "Ekhon porikka sesh", "Ekhon porikkha sesh"), List.of("porikkha"), "put back"); is(v.hears(l, Roman.same("এখন পরীক্ষা শেষ"), "- - -"), "Ekhon porikkha sesh", "stays");
        typed = v.hears(l, Roman.same("আমি বলছি"), "- -"); is(typed, "Ami bolchi", "bolchi"); is(v.right(l, typed, "Ami bolsi"), List.of("bolsi"), "another spelling"); is(v.hears(l, Roman.same("আমি বলছি"), "- -"), "Ami bolsi", "goes in"); is(v.right(l, "Ami bolsi", "Ami bolchi"), List.of("bolchi"), "put back"); is(v.hears(l, Roman.same("আমি বলছি"), "- -"), "Ami bolchi", "stays");
        typed = v.hears(l, Roman.same("এখন ঘরের কাজ"), "- - -"); is(typed, "Ekhon ghorer kaj", "ghorer"); is(v.right(l, typed, "Ekhon ghorar kaj"), List.of(), "it could be another word"); is(l.once, List.of("ghorar"), "so once more"); is(v.hears(l, Roman.same("এখন ঘরের কাজ"), "- - -"), typed, "stays until then");
        is(v.right(l, typed, "Ekhon ghorar kaj"), List.of("ghorar"), "the second time"); is(v.hears(l, Roman.same("এখন ঘরের কাজ"), "- - -"), "Ekhon ghorar kaj", "goes in"); v.other = -10;
        typed = v.hears(l, Roman.same("ওই মিনা এসেছে"), "- - -"); is(v.right(l, typed, typed.replace("mina", "rina")), List.of(), "somebody else is meant");
        typed = v.hears(l, Roman.same("আমি ক্লাউড খুলছি"), "- Claude -"); is(typed.split(" ")[1], "cloud", "an English word in it"); is(v.right(l, typed, typed.replace("cloud", "Claude")), List.of("Claude"), "put right");
        is(v.hears(l, Roman.same("ক্লাউড আর ক্লাউড"), "- - Claude"), "Cloud ar Claude", "each in its place"); is(v.ways.get(0), "Claude", "asks for it");
        typed = v.hears(l, Roman.same("ফাইলটা পাঠাও"), "- -"); v.right(l, typed, typed.replace("pathao", "pathaw")); is(v.hears(l, Roman.same("পাঠাও"), "-").toLowerCase(), "pathaw", "a spelling that no other word has");
        System.out.println(bad == 0 ? "both words: all right" : bad + " wrong");
    }
    /** What is only this user's. All names and addresses here are made up. */
    static void personal() {
        String[] clean = {"I, I think we should go.", "I think we should go.", "I think, ah, we should go.", "I think we should go.", "It was, it was a good day for the for the team.", "It was a good day for the team.", "Um, so we go.", "So we go.", "Um.", "",
            "আমি, আমি কালকে যাবো।", "আমি কালকে যাবো।", "আমি কালকে আমি কালকে যাবো।", "আমি কালকে যাবো।", "উম, কিন্তু কিন্তু আমি যাবো।", "কিন্তু আমি যাবো।", "না। উম। যাবো।", "না। যাবো।"};
        for (int i = 0; i < clean.length; i += 2) is(Slips.clean(clean[i]), Roman.same(clean[i + 1]), "slips");
        for (String s : new String[] {"আস্তে আস্তে বলো, কি কি লাগবে?", "না না, বড় বড় দুইটা।", "বইটা আমার, আমার ভাই জানে।", "এই এই জিনিস লাগবে।", "হুম।", "অ, আ, ই", "He said that that is very, very good.", "No, no, I had had enough. I log in in the morning.",
            "That is what it was, it was good.", "Uh huh, right.", "It is 0 1 1 5 5.", "C a a t", "যে যে আসবে আর যার যার কাজ"}) is(Slips.clean(s), Roman.same(s), "said twice on purpose");
        System.out.println(bad == 0 ? "slips: all right" : bad + " wrong");
        Learned l = l(); is(l.compare("Ami mokalu te kaj kori ekhon", "Ami Mokkaloo te kaj kori ekhon"), List.of("Mokkaloo"), "a brand");
        is(l.apply("Mokalu valo, mokalo o moka lu o, moka na."), "Mokkaloo valo, Mokkaloo o Mokkaloo o, moka na.", "by its sound");
        l = l(); is(l.compare("Ami moka lu te kaj kori ekhon", "Ami Mokkaloo te kaj kori ekhon"), List.of("Mokkaloo"), "two words are one"); is(l.apply("moka lu, moka te"), "Mokkaloo, moka te", "two words the next time");
        l = l(); is(l.compare("আমি মোকালু তে কাজ করি", "আমি Mokkaloo তে কাজ করি"), List.of("Mokkaloo"), "from Bangla letters"); is(l.apply("মোকালো তে"), "Mokkaloo তে", "from Bangla letters the next time");
        l = l(); is(l.compare("I work at Joka lo every day", "I work at Mokkaloo every day"), List.of("Mokkaloo"), "badly heard"); is(l.compare("I work at Moku every day", "I work at Mokkaloo every day"), List.of("Mokkaloo"), "badly heard in another way");
        is(l.apply("Joka lo and Moku, jokalo"), "Mokkaloo and Mokkaloo, jokalo", "both the next time");
        String[][] many = {{"Ami mokalu te nushrot er sathe tanver", "Ami Mokkaloo te Nusrat er sathe Tanvir", "[Mokkaloo, Nusrat, Tanvir]"}, {"mokalu nushrot tanver ashbe", "Mokkaloo Nusrat Tanvir ashbe", "[Mokkaloo, Nusrat, Tanvir]"},
            {"Ami kajta korteci ekhon jaiteci pore khaiteci", "Ami kajta kortesi ekhon jaitesi pore khaitesi", "[kortesi, jaitesi, khaitesi]"}, {"ask tanver and moka lu and nushrot now", "ask Tanvir and Mokkaloo and Nusrat now", "[Tanvir, Mokkaloo, Nusrat]"}};
        for (String[] m : many) {
            l = l(); is(l.compare(m[0], m[1]).toString(), m[2], "many at once"); is(l.apply(m[0]), m[1], "all of them the next time");
        }
        l = l(); is(l.compare("ami kal nushrot er kache gelam", "ami kalke Nusrat er kache gelam"), List.of("Nusrat"), "one sure"); is(l.once, List.of("kalke"), "and one everyday word once");
        l = l(); is(l.compare("Kalke amra sobai mile ghurte jabo okhane", "Kal tomra shob miye ghumate chao ekhane keno bolo"), List.of(), "rewritten, though some of it sounds alike"); is(l.words.size(), 0, "nothing kept of that");
        String[][] english = {{"i think i'm ok, but dont tell him on monday.", "I think I'm OK, but don't tell him on Monday.", "a"}, {"Its tail is long. Lets go. It may rain in may. ill send it, its okay.", "Its tail is long. Let's go. It may rain in May. I'll send it, it's okay.", "b"},
            {"She let's me know, and they march on 5 march.", "She let's me know, and they march on 5 March.", "c"}, {"Write to a@facebook.com or www.youtube.com, or open my_google.pdf.", "Write to a@facebook.com or www.youtube.com, or open my_google.pdf.", "addresses"}};
        for (String[] e : english) is(Proper.text(e[0]).substring(1), e[1].substring(1), e[2]);
        is(Proper.text("আমি facebook এ আছি"), "আমি Facebook এ আছি", "between Bangla letters");
        for (String s : new String[] {"ai phone ta bhalo", "The best of its time, and its only child.", "SAMSUNG isn\u2019t here", "ami i to jani"}) is(Proper.text(s).replace("I to", "i to"), s, "left alone");
        is(Proper.text("Its time to go."), "It's time to go.", "time to");
        l = l(); is(l.compare("I will meet him there tomorrow", "I will meet Tanvir there tomorrow"), List.of(), "a name instead of another word");
        l = l(); l.names.own.addAll(List.of("Nusrat", "Jahan")); is(l.apply("ami nushrat, jahaner bon"), "ami Nusrat, Jahaner bon", "the own name"); is(l.apply("আমি নুসরাত"), "আমি নুসরাত", "in its letters");
        l.compare("ask Nusrat now please", "ask Nosrat now please"); is(l.apply("ask nosrat and nusrat"), "ask Nosrat and Nusrat", "another person");
        l = l(); for (int i = 0; i < 2; i++) l.look("Kalke dekha hobe", "I saw Tanvir there. Kalke dekha hobe"); is(l.apply("tanveer ashbe"), "tanveer ashbe", "typed twice"); l.look("Kalke dekha hobe", "With Tanvir"); is(l.apply("tanveer ashbe"), "Tanvir ashbe", "typed three times");
        l = l(); l.look("x", "mail Tanvir@example.com or A1b Zq9 http://Foo/Bar, The Office. Sentence"); is(l.names.all.size(), 0, "no names");
        l = l(); l.names.sure("Anika"); l.names.sure("Pathao"); is(l.apply("anik ke pathai"), "anik ke pathai", "others that sound alike");
        System.out.println(bad == 0 ? "names: all right" : bad + " wrong");
        Details d = new Details(); d.all.put("email", "nusrat.test@example.com"); d.all.put("phone", "01700000000"); d.all.put("name", "Nusrat Jahan"); d.all.put("address", "House 1, Road 2"); d.all.put("office address", "Level 5");
        String[] says = {"My email.", "nusrat.test@example.com", "my-email", "nusrat.test@example.com", "আমার ইমেইল।", "nusrat.test@example.com", "মাই ইমেইল", "nusrat.test@example.com", "মাই মেল।", "nusrat.test@example.com", "মাইফুল নেইম।", "Nusrat Jahan", "My email a dress.", "nusrat.test@example.com", "আমার ফোন নাম্বার।", "01700000000", "My full name.", "Nusrat Jahan", "আমার ঠিকানা লিখো।", "House 1, Road 2",
            "My email and my phone number.", "nusrat.test@example.com and 01700000000", "My email is my email.", "My email is nusrat.test@example.com", "Call me at my phone number.", "Call me at 01700000000", "Office address.", "Level 5", "অফিস অ্যাড্রেস।", "Level 5", "Hello. My email. Thanks.", "Hello. nusrat.test@example.com Thanks."};
        for (int i = 0; i < says.length; i += 2) is(d(d, says[i]), Roman.same(says[i + 1]), says[i]);
        for (String s : new String[] {"I checked my email.", "Send it to my email.", "আমার ইমেইল চেক করো।", "আমার ফোন নাম্বার বদলাইছি।", "What is my email?", "What is my email.", "My phone number is broken.", "The office address is wrong."}) is(d(d, s), s, "only talks about it");
        is(Details.without(d.mark("My email.")), "", "nothing to learn from"); is(new Details().mark("My email."), "My email.", "nothing saved");
        System.out.println(bad == 0 ? "details: all right" : bad + " wrong");
    }
    /** Voices, as far as the filter knows them: how loud they are, in decibels, and for how long. */
    static short[] sound(double... parts) {
        int n = 0;
        for (int i = 1; i < parts.length; i += 2) n += (int) (parts[i] * 16000);
        short[] s = new short[n];
        for (int p = 0, at = 0; p < parts.length; p += 2) for (int i = 0; i < (int) (parts[p + 1] * 16000); i++) s[at++] = (short) (Math.sin(i * 0.3) * Math.pow(10, parts[p] / 20) * 1.414 * 32767);
        return s;
    }
    static short[] filter(short[] x, KeylessNear n) {
        short[] out = new short[x.length + 9];
        int at = 0;
        for (int i = 0; i < x.length; i += 777) for (short v : n.hear(Arrays.copyOfRange(x, i, Math.min(x.length, i + 777)))) out[at++] = v;
        for (short v : n.finish()) out[at++] = v;
        return Arrays.copyOf(out, at);
    }
    /** Whether some or all of it was left as it was; else there is only the noise of the room. */
    static boolean heard(short[] x, short[] y, double from, double to) { for (int i = (int) (from * 16000); i < to * 16000; i += 320) if (Arrays.equals(x, i, Math.min(i + 320, x.length), y, i, Math.min(i + 320, x.length))) return true; return false; }
    static boolean same(short[] x, short[] y, double from, double to) { return Arrays.equals(x, (int) (from * 16000), (int) (to * 16000), y, (int) (from * 16000), (int) (to * 16000)); }
    static double loud(short[] x, double from, double to) { double all = 0; int a = (int) (from * 16000), b = (int) (to * 16000); for (int i = a; i < b; i++) all += x[i] / 32768.0 * (x[i] / 32768.0); return 10 * Math.log10(all / (b - a)); }
    static void voices() {
        short[] x = sound(-70, 1, -40, 2, -70, 0.5, -18, 2, -70, 0.5, -40, 2, -70, 0.5, -26, 1, -70, 0.5, -40, 1);
        for (float usual : new float[] {Float.NaN, -18, -10, -30}) {
            KeylessNear n = new KeylessNear(usual, true);
            short[] y = filter(x, n);
            is(y.length, x.length, usual + ": nothing of the length is lost");
            is(same(x, y, 3.5, 5.5) && same(x, y, 8.5, 9.5), true, usual + ": the user is heard, softer too");
            is(Math.abs(20 * Math.log10(n.louder()) - (Float.isNaN(usual) ? 0 : 8)) < 2, true, usual + ": and then by the Bangla pack " + n.louder() + " times louder");
            is(heard(x, y, 6, 8), false, usual + ": a quieter voice in a pause");
            is(Math.abs(loud(y, 6, 8) + 70) < 2, true, usual + ": only the room is left there, " + loud(y, 6, 8));
            if (usual == -18) is(heard(x, y, 1, 3), false, "a quieter voice before the first word");
            is(Math.abs(n.near() + 18) < 2, true, usual + ": remembers how loud");
            is(same(x, filter(x, new KeylessNear(usual, false)), 1, 11), true, usual + ": all voices are heard if the user wants that");
        }
        for (double s : new double[] {0.01, 1.5, 9}) { KeylessNear n = new KeylessNear(-18, true); short[] w = sound(-45, s); is(Arrays.equals(filter(w, n), w), true, "someone who only whispers, " + s + " s"); is(s < 1 || Math.abs(20 * Math.log10(n.louder()) - 35) < 2, true, "a whisper is heard " + n.louder() + " times louder"); }
        for (double db : new double[] {-8, -75}) { KeylessNear n = new KeylessNear((float) db, true); filter(sound(db, 2), n); is(Math.round(20 * Math.log10(n.louder())), db == -8 ? 0L : 45L, "not less loud than it was, and not without end, " + db); }
        for (float usual : new float[] {Float.NaN, -18}) is(Arrays.equals(filter(new short[50000], new KeylessNear(usual, true)), new short[50000]), true, usual + ": silence");
        is(loud(filter(sound(-150, 1, -18, 1, -150, 1, -40, 1, -150, 1), new KeylessNear(-18, true)), 3.1, 3.9) < -80, true, "where the room makes no noise there is none");
        // Words begin and end softly. What is as soft after a pause is somebody else's.
        for (double[] soft : new double[][] {{-70, 1, -18, 1, -42, 0.45, -70, 1}, {-70, 1, -42, 0.45, -18, 1, -70, 1}}) { short[] w = sound(soft); is(same(w, filter(w, new KeylessNear(-18, true)), 1, 2.45), true, "soft " + (soft[2] == -18 ? "end" : "beginning")); }
        for (double[] soft : new double[][] {{-70, 1, -18, 1, -70, 0.35, -42, 0.45, -70, 1}, {-70, 1, -42, 0.45, -70, 0.35, -18, 1, -70, 1}}) { short[] w = sound(soft); double at = soft[2] == -18 ? 2.42 : 1; is(heard(w, filter(w, new KeylessNear(-18, true)), at, at + 0.38), false, "not after a pause"); }
        // As loud as the user gets while they think, a voice before their first word is somebody else's.
        short[] z = sound(-31, 2, -70, 0.3, -18, 2, -31, 1.5, -18, 1, -70, 0.3, -35, 2), y = filter(z, new KeylessNear(-18, true));
        is(heard(z, y, 0, 1.9), false, "another voice before the first word");
        is(same(z, y, 2.3, 6.8), true, "softer in between");
        is(heard(z, y, 7.2, 9), false, "another voice after the last word");
    }
    public static void main(String[] a) throws Exception {
        voices();
        ends();
        Learned l = l();
        is(l.compare("I will send it to Jamel tomorrow.", "Hi. I will send it to Jamil tomorrow. Bye"), List.of("Jamil"), "a name");
        is(l.apply("Jamel is here, jamel."), "Jamil is here, Jamil.", "used the next time");
        l = l(); is(l.compare("I will send it tomorrow.", "I will send it tomorrow."), List.of(), "nothing changed"); is(l.words.size(), 0, "nothing kept");
        l = l(); is(l.compare("I will send it tomorrow.", "Please bring the car on Monday."), List.of(), "rewritten");  is(l.words.size(), 0, "rewritten: nothing kept");
        l = l(); is(l.compare("I will send it tomorrow.", "I will send it on Monday."), List.of(), "another word"); is(l.words.size(), 0, "another word: nothing kept");
        l = l(); is(l.compare("I will send it tomorrow.", ""), List.of(), "sent and gone");
        l = l(); is(l.compare("I will send it tomorrow.", "I will send it tomorrow. And one more thing about this"), List.of(), "went on writing"); is(l.words.size(), 0, "went on writing: nothing kept");
        l = l(); is(l.compare("তুমি প্রেজেন্টেশনটা রেডি করে রাখো", "তুমি প্রেজেন্টেশনটা রেডি করে রাইখো।"), List.of("রাইখো"), "Bangla as spoken"); is(l.apply("কাজটা করে রাখো।"), "কাজটা করে রাইখো।", "Bangla used");
        l = l(); is(l.compare("আমি কাল যাব না", "আমি কালই যাব না"), List.of(), "an everyday word once"); is(l.apply("আমি কাল যাব"), "আমি কাল যাব", "an everyday word is not changed yet");
        is(l.compare("আমি কাল যাব না", "আমি কালই যাব না"), List.of("কালই"), "an everyday word twice");
        l = l(); is(l.compare("Bhai meeting ta porshu hobe", "Bhai meeting ta poroshu hobe"), List.of("poroshu"), "Bangla in English letters");
        l = l(); is(l.compare("relay is on", "Relay is on"), List.of(), "only a capital at the start"); is(l.compare("I use relay now", "I use Relay now"), List.of("Relay"), "a capital in the middle");
        l = l(); l.compare("ask Jamel now please", "ask Jamil now please"); l.compare("ask Jamil now please", "ask Jamel now please"); is(l.apply("ask Jamil and Jamel"), "ask Jamel and Jamel", "changed back");
        l = l(); is(l.compare("It is 14 people", "It is 15 people"), List.of(), "a number");
        l = l(); is(l.compare("hello hello hello", "hello hello hello"), List.of(), "the same word again");
        l = l(); is(l.compare("Kiron", "Kiran"), List.of("Kiran"), "a single word");
        System.out.println(bad == 0 ? "learning: all right" : bad + " wrong");
        personal();
        said(a[0]);
        // Syllables of 0.2 s with 0.1 s between them, over the hiss of a room, from someone quiet to someone loud.
        for (int loud : new int[] {150, 600, 3000}) {
            float[] speaks = moves(loud), rests = moves(0);
            is(speaks[0] > 0.8f, true, "the ring moves with a voice of " + loud + " (" + speaks[0] + ")");
            is(speaks[1] < 0.35f, true, "and goes back between the syllables (" + speaks[1] + ")");
            is(rests[0], 0f, "it rests in a quiet room");
        }
        System.out.println(bad == 0 ? "loudness: all right" : bad + " wrong");
        Roman r = new Roman(list(a[0], "roman"), list(a[0], "letters"), list(a[0], "english"));
        is(r.text("অফিসের মিটিংটা কালকে, ব্যাংকের রিপোর্টের লাইনের কাজ তারপরও হবে।").matches("Office er .*bank er report er line er .*tarporo .*"), true, "whose it is, not who does it");
        is(r.text("অফিসার আর ডিজাইনার।").matches("(?i)Officer ar designer\\."), true, "who does it");
        for (String odd : new String[] {"\u09cd", "\u0981", "ক \u09cd খ", "\u09bc।"}) is(r.text(odd) != null, true, "signs without a letter");
        String[] w = {"হয়েছে","hoise","হয়েছিল","hoisilo","করেছি","korsi","করেছেন","korsen","বলেছিলাম","bolsilam","গিয়েছে","gese","গেছে","gese","দিয়েছে","dise","খেয়েছি","khaisi","পেয়েছেন","paisen","এসেছে","aise","দেখেছো","dekhso","পাঠিয়েছি","pathaisi",
            "বুঝতেছি","bujtesi","কাজটা","kajta","জার্মানির","Germanyr","ফেসবুকে","Facebook e","গ্রুপে","group e","রাশিয়ার","Russiar","ব্রাউজারের","browser er","পোস্টও","post o","ওকে","ok","ফোন","phone","ফোনে","phone e","অফিসে","office e","হইছে","hoise","নেই","nai","করছি","korchi","হচ্ছে","hocche","দিচ্ছি","dicchi","আছি","achi","আচ্ছা","accha","ঠিক","thik","বেছে","beche","ভাই","vai","ভালো","valo","একটা","ekta","কাছে","kache","পাছে","pache","আছে","ache","ছিলাম","chilam","যাচ্ছে","jacche","গাছ","gach","মাছ","mach","কিছু","kichu","পাঠাও","pathao","উঠছি","uthchi","ঘরেই","ghorei"};
        for (int i = 0; i < w.length; i += 2) is(r.word(Roman.same(w[i])), w[i + 1], w[i]);
        r.spoken = false; is(r.word(Roman.same("হয়েছে")), "hoyeche", "as heard"); r.sign = "s"; is(r.word(Roman.same("হচ্ছে")), "hosse", "s"); r.sign = "c"; is(r.word("আছি"), "aci", "c"); r.sign = "ch"; r.spoken = true;
        r.brief = true; is(r.text(Roman.same("আমার অনেক ভালো লাগছে")), "Amr onk vlo lagche", "short"); r.brief = false;
        System.out.println(bad == 0 ? "letters: all right" : bad + " wrong");
        is(r.text("আমি কালকে বিকালে অফিসে যাব, তুমি একটু ফোন দিও।"), "Ami kalke bikale office e jabo, tumi ektu phone dio.", "a sentence");
        // English words the Bangla pack writes in Bangla letters, on the list and off it, with and without an ending.
        String[] mixed = {"বিজি","busy","এনসিওর","ensure","শিওর","sure","অ্যাজিউম","assume","মিটিংটা","meeting ta","ক্লায়েন্টকে","client ke","সেকশনের","section er","ইউজারের","user er","মেনুতে","menu te","লিংকটা","link ta","বাসে","bus e","ভিডিওর","videor","উইন্ডোর","windowr","প্যানেলে","panel e","টেকচার","texture","সেমিকোলন","semicolon","লাইব্রেরিজ","libraries","পটেনশিয়াল","potential",
            // and Bangla ones that sound like English
            "পারে","pare","হাতটা","hatta","কই","koi","কেনো","keno","রবি","robi","কম","kom","হল","holo","দিন","din","তার","tar","করে","kore","বসে","bose","মাসে","mashe"};
        for (int i = 0; i < mixed.length; i += 2) is(r.word(Roman.same(mixed[i])), mixed[i + 1], mixed[i]);
        is(r.text("ভাই মিটিংটা কি ক্যান্সেল হইছে?"), "Vai meeting ta ki cancel hoise?", "a mixed sentence");
        System.out.println(bad == 0 ? "mixed words: all right" : bad + " wrong");
        String[] asks = {"তুমি কি আজকে আসবে","কখন আসবি","দাম কত","ভাই কোথায় আছেন এখন","তুমি আমাকে ফোন দাও নাই কেন","ওষুধ খাইছো নাকি","কে কে যাবে আমাদের সাথে","কোন কালারটা নিবো","তাহলে আমি এখন কি করব"},
            tells = {"আমি জানি না সে কখন আসবে","কি যে বলো না তুমি","কত সুন্দর একটা জায়গা","কেউ কিছু বললে আমাকে জানাবা","কোন সমস্যা হলে আমাকে ফোন দিও","কোন সমস্যা নাই","কেন জানি আজকে ভালো লাগছে না","কতক্ষণ ধরে অপেক্ষা করছি","ওকে জিজ্ঞেস করো কখন যাবে","করিম কে ফোন দিও","আমরা সবাই মিলে যাব","I know what to do"};
        for (String s : asks) is(Marks.asks(s), true, s);
        for (String s : tells) is(Marks.asks(s), false, s);
        is(Marks.questions("তুমি কি আসবা। আমি জানি না কখন আসবো। কেমন আছো।"), "তুমি কি আসবা? আমি জানি না কখন আসবো। কেমন আছো?", "question marks");
        is(Marks.questions("দাম কত"), "দাম কত?", "no mark at all");
        is(Marks.questions("How are you? It is 2.5 km."), "How are you? It is 2.5 km.", "English stays");
        is(lines("নাম্বার ওয়ান দুধ আনতে হবে নাম্বার টু ডিম আনতে হবে।"), "\n1. দুধ আনতে হবে।\n2. ডিম আনতে হবে।|", "a list in one go");
        is(lines("কালকের কাজ।", "এক নম্বর দুধ আনতে হবে।", "দুই নম্বর ডিম আনতে হবে।", "তিন নম্বর বিল দিতে হবে।", "আর কিছু না।"), "কালকের কাজ।||\n1. দুধ আনতে হবে।\n2. ডিম আনতে হবে।|\n3. বিল দিতে হবে।|আর কিছু না।|", "a list with pauses");
        is(lines("Number one, send the file.", "Number two, call the client."), "|\n1. Send the file.\n2. Call the client.|", "a list in English");
        for (String s : new String[] {"এক নম্বর গেট দিয়ে ঢুকে দুই নম্বর গেট দিয়ে বের হবা।", "এক নম্বর আর দুই নম্বর বাস যায়।", "ছয় নম্বর বাসে আসো।", "আমাদের গ্যাসের নতুন লাইন লাগবে।", "বাসায় নতুন লাইন লাগবে।"}) is(lines(s), Roman.same(s) + "|", s);
        is(lines("এক নাম্বার জিনিস ভাই।", "আমি নিব।", "কালকে দিও।"), "|এক নাম্বার জিনিস ভাই। আমি নিব।|কালকে দিও।|", "no second point");
        is(lines("এক নাম্বার জিনিস ভাই।"), "|এক নাম্বার জিনিস ভাই।", "nothing after it");
        is(lines("আমি আজকে আসব না নতুন লাইন কালকে দেখা হবে।"), "আমি আজকে আসব না\nকালকে দেখা হবে।|", "a new line");
        System.out.println(bad == 0 ? "marks and lines: all right" : bad + " wrong");
        long t = System.nanoTime();
        int n = 0;
        for (String s : new String[] {"নিপলটোন", "গ্রাফটিং", "ব্রেনওয়াশড", "স্ক্রিবলার", "কম্প্রেসরগুলোর", "ট্রান্সপন্ডারের", "হাইপোথিসিসটা", "ডিকম্প্রেশনে"}) { r.word(Roman.same(s)); n++; }
        System.out.println("a word on no list takes " + (System.nanoTime() - t) / n / 1000 + " µs");
        if (bad > 0) System.exit(1);
    }

    /** What is written when these are heard one after the other, each with the mark that is known to be behind the one before it: null if none is. */
    static String flow(String... all) {
        Ends e = new Ends();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < all.length; i += 2) {
            e.know(all[i]);
            if (all[i + 1].isEmpty()) { e.nothing(); continue; }
            String mark = e.mark();
            boolean on = e.on();
            b.append(mark).append(b.length() == 0 ? "" : on ? "+" : " ").append(e.next(all[i + 1]));
        }
        return b.append(e.mark()).toString();
    }

    /** What is written when somebody goes on a while later: `typed` went in behind the first words, and `now` is there. */
    static String later(String first, String typed, String now, String behind, String then) {
        Ends e = new Ends();
        String all = e.next(first);
        e.later(typed, now, behind);
        then = e.first(then);
        all += e.mark() + (e.on() ? "+" : " ");
        return all + e.next(then) + e.mark();
    }

    static void ends() {
        is(flow(null, "I went home.", null, "It was late."), "I went home. It was late.", "nobody can tell"); is(flow(null, "I went home.", ".", "It was late."), "I went home. It was late.", "two sentences");
        is(flow(null, "I think we should.", "", "go home.", ",", "if you like."), "I think we should+go home,+if you like.", "one sentence"); is(flow(null, "Is it late.", "?", "I think so."), "Is it late? I think so.", "a question after all");
        is(flow(null, "আপনি কি কালকে।", "", "আসবেন।"), "আপনি কি কালকে+আসবেন?", "a question in two parts"); is(flow(null, "তুমি কি আসবা।", "।", "আমি যাব।"), "তুমি কি আসবা? আমি যাব।", "a question before the next one"); is(flow(null, "দাম কত", null, "বলো।"), "দাম কত? বলো।", "no mark at all");
        is(flow(null, "It is today,", ",", "they are."), "It is today,+they are.", "one comma is enough"); is(flow(null, "It is today,", null, "they are."), "It is today,+they are.", "a comma at the end"); is(flow(null, "It is today,", "", "they are."), "It is today+they are.", "no comma after all");
        is(flow(null, "It is today,", ".", "They are."), "It is today. They are.", "the end and no comma"); is(flow(null, "It is today,", null, "", ".", "They are."), "It is today. They are.", "the end after an um");
        is(flow(null, "I went to the.", "", "", ",", "market."), "I went to the+market.", "only an um between them"); is(flow(null, "I went home", "", "", ".", "It was late."), "I went home. It was late.", "an um between two sentences");
        is(flow(null, "One. Two and.", "", "three. Four."), "One. Two and+three. Four.", "more than one at once"); is(flow(null, "It is 2.5.", "", "km."), "It is 2.5+km.", "a number"); is(flow(null, "আমার নাম।", "", "\n1. এক।"), "আমার নাম+\n1. এক।", "a new line");
        is(flow(null, "\ue000", ".", "\ue001"), "\ue000 \ue001", "the user's own details stay without marks"); is(flow(null, "Write to \ue000.", ".", "Thanks."), "Write to \ue000. Thanks.", "but not inside a sentence");
        is(Learned.holds("well, I don’t think so. ok", "I don't think so."), true, "it is there"); is(Learned.holds("something else", "I don't think so."), false, "it is not there"); is(Learned.holds("", "Yes."), false, "nothing is there");
        for (String[] s : new String[][] {{"I think so.", "I think so", "."}, {"I think so. ", "I think so.", ". "}, {"I think so", " think so", ""}, {"I think so.\n", "I think so", null}, {"I think so. Or", "I think so", null}, {"", "I think so", null},
                {"ভাবছিলাম যে।", "ভাবছিলাম যে", "।"}, {"Well...", "...", null}, {"I don’t\u00a0think.", "I don't think", "."}}) is(Ends.between(s[0], s[1]), s[2], "behind the last words: " + s[0]);
        is(later("I was thinking that maybe.", ".", ".", "", "we should go."), "I was thinking that maybe+we should go.", "one sentence, said in two goes"); is(later("In the keyless", "", "", ".", "So it is good."), "In the keyless. So it is good.", "no mark yet");
        is(later("In the keyless", "", "", null, "So it is good."), "In the keyless. So it is good.", "nobody can tell"); is(later("আমি যাব", "", "", null, "তুমি আসো।"), "আমি যাব। তুমি আসো।", "the same in Bangla"); is(later("I went home.", ".", ".", null, "it was late."), "I went home. It was late.", "a new sentence has a capital");
        is(later("Is it late.", ".", "?", "", "we should go."), "Is it late? We should go.", "the mark was changed by hand"); is(later("It is late.", ".", "", ".", "so we go."), "It is late+so we go.", "the full stop was taken away by hand");
        System.out.println(bad == 0 ? "ends: all right" : bad + " wrong");
    }

    /** What is typed after each sentence, and at the end. */
    static String lines(String... sentences) {
        Marks m = new Marks();
        StringBuilder b = new StringBuilder();
        for (String s : sentences) b.append(m.next(s)).append('|');
        return b.append(m.rest()).toString();
    }

    static byte[] list(String folder, String name) throws Exception {
        try (var in = new java.util.zip.GZIPInputStream(new java.io.FileInputStream(folder + "/" + name + ".bin"))) { return in.readAllBytes(); }
    }
}
