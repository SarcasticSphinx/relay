package dev.relayapp;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.InputMethod;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.util.List;
import java.util.Set;

/**
 * Speaking instead of typing: a small ring in the free strip under the keys. A tap starts and ends listening; held down, it listens until it is let
 * go. The words go into the field, and all of it stays on the phone. There is one only where Packs.fit(), as Android 12 lacks parts of this.
 * Main thread only.
 */
final class Keyless implements Ear.Heard {
    static final String ON = "keyless", AGREED = "keylessAgreed", SPEAK = "keylessSpeak", ROMAN = "keylessRoman", SIGN = "keylessSign", SPOKEN = "keylessSpoken",
            BRIEF = "keylessBrief", NEAR = "keylessNear", LEVEL = "keylessLevel";
    /** How long the packs stay in memory after the keyboard was last there. */
    private static final long KEPT = 120_000;

    private final ClipService service;
    private final WindowManager windows;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;
    final Packs packs;
    private Ear ear;
    private Knob knob;
    private WindowManager.LayoutParams place;
    /** Whether a field is in use that may be spoken into, whether the app allows learning from it, and whether the next sentence is the first one. */
    private boolean field, may, first;
    /** Whether that comes right behind what was said the last time, so that it may go on with it. */
    private boolean goesOn;
    /** What is being heard was not meant for a field: the finger only came past the ring. */
    private boolean unwanted;
    /** Whether the last thing typed was a new line. */
    private boolean broke;
    /** The mark at the end of the last sentence, until it is clear that it belongs there; the last letters that went in, and the mark behind them. */
    private Ends ends = new Ends();
    private String last = "", stood = "";
    /** All that was said this time, what the field held before, and whether some of it found no field. */
    private final StringBuilder said = new StringBuilder();
    private String before;
    private boolean lost;
    private KeylessNear near;
    /** Null where the field has only one line. */
    private Marks marks;
    /** The lists of Bangla and English words, and the same where Bangla is to be written in English letters, or else null. */
    private Roman lists, roman;
    private boolean opening;
    private Learned learned;
    /** What it needs to know about words for that: the everyday ones, and all there are in English. */
    private Set<String> everyday;
    private Words english;
    private Details details = new Details();
    /** What went into the field last, the field as it was a moment ago, and how often it has been looked at. */
    private final StringBuilder typed = new StringBuilder();
    private String held = "";
    private int looks, still;
    /** Whether the field has changed since. */
    private boolean edited;

    Keyless(ClipService service) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        prefs = service.prefs();
        dp = service.getResources().getDisplayMetrics().density;
        packs = new Packs(service, this::packsChanged);
    }

    static boolean mayHear(Context c) {
        return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    boolean isOn() {
        return prefs.getBoolean(ON, false) && mayHear(service);
    }

    void setOn(boolean on) {
        prefs.edit().putBoolean(ON, on).apply();
        apply();
    }

    private void packsChanged() {
        if (Packs.ready(service)) apply();
        service.stateChanged();
    }

    /** Android lets an accessibility service type only if it asks for that, which Relay does only while this is on. */
    void apply() {
        boolean on = isOn(), ready = on && Packs.ready(service);
        AccessibilityServiceInfo info = service.getServiceInfo();
        if (info != null) {
            int flags = ready ? info.flags | AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR : info.flags & ~AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR;
            if (flags != info.flags) {
                info.flags = flags;
                service.setServiceInfo(info);
            }
        }
        if (on && !ready) packs.fetch();
        if (ready && ear == null) {
            ear = new Ear(service);
            everyday = Packs.everyday(service);
            english = new Words(Packs.list(service, "words.bin"));
        }
        if (!ready) end();
        else styleChanged();
        update();
    }

    /** Relay is turned off, or Keyless is. */
    void end() {
        main.removeCallbacksAndMessages(null);
        forget();
        opening = false;
        field = false;
        typed.setLength(0);
        hide();
        if (ear != null) ear.close();
        ear = null;
        lists = roman = null;
        everyday = null;
        english = null;
    }

    /** Removes the packs. Keyless is off then. */
    void removePacks() {
        packs.remove();
        service.stateChanged();
    }

    /** The way of writing that was chosen in Relay. Where both languages are spoken, the lists are needed in any case: they tell them apart. */
    void styleChanged() {
        boolean wants = prefs.getBoolean(ROMAN, false) && !"en".equals(language()), needs = wants || "auto".equals(language());
        if (!needs) lists = null;
        roman = wants ? lists : null;
        if (roman != null) style();
        if (!needs || lists != null || opening) return;
        opening = true;
        new Thread(() -> {
            Roman now = Packs.roman(service);
            main.post(() -> {
                opening = false;
                if (ear == null) return;
                lists = now;
                styleChanged();
            });
        }, "Keyless letters").start();
    }

    private void style() {
        roman.sign = prefs.getString(SIGN, "ch");
        roman.spoken = prefs.getBoolean(SPOKEN, true);
        roman.brief = prefs.getBoolean(BRIEF, false);
    }

    /** "auto" for Bangla and English, or only "bn" or "en". */
    private String language() {
        return prefs.getString(SPEAK, "auto");
    }

    // ---- The field

    /** Android asks for this when it lets the service type. */
    InputMethod typing() {
        return new InputMethod(service) {
            @Override public void onStartInput(EditorInfo in, boolean restarting) {
                super.onStartInput(in, restarting);
                field = in != null && in.inputType != 0 && !secret(in.inputType);
                may = field && (in.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0;
                update();
            }

            /** With every letter, so that a word counts that was put right just before the message was sent. */
            @Override public void onUpdateSelection(int oldStart, int oldEnd, int start, int end, int composing, int composingEnd) {
                super.onUpdateSelection(oldStart, oldEnd, start, end, composing, composingEnd);
                if (main.hasCallbacks(look) && !see()) learn();
            }

            @Override public void onFinishInput() {
                super.onFinishInput();
                field = false;
                stop();
                learn();
                update();
            }
        };
    }

    private static boolean secret(int type) {
        int kind = type & InputType.TYPE_MASK_CLASS, sort = type & InputType.TYPE_MASK_VARIATION;
        return kind == InputType.TYPE_CLASS_TEXT && (sort == InputType.TYPE_TEXT_VARIATION_PASSWORD || sort == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || sort == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) || kind == InputType.TYPE_CLASS_NUMBER && sort == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    private InputMethod.AccessibilityInputConnection connection() {
        InputMethod in = service.getInputMethod();
        return in == null || !field ? null : in.getCurrentInputConnection();
    }

    // ---- Where the ring is. It belongs to the keyboard's own window, so that Android moves the two as one: up, down, and with the app on the way
    // home. No event says early enough when that happens. Before Android 14 it is only over the keyboard, and goes when that starts to move.

    private static final boolean JOINS = Build.VERSION.SDK_INT >= 34;
    /** Where the taps go. */
    private Hand hand;
    /** Holds the ring in the keyboard's window, and which one that is; null while it is only over the keyboard. */
    private SurfaceControlViewHost host;
    private SurfaceControlViewHost.SurfacePackage surface;
    private int window = -1;
    /** How often the keyboard's window could not be asked where it is, and whether the keyboard has been at its place. */
    private int tries;
    private boolean arrived;

    /** The keyboard; null without one. */
    private AccessibilityWindowInfo keyboard(Rect at) {
        for (AccessibilityWindowInfo w : service.getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            w.getBoundsInScreen(at);
            if (at.height() > 100 * dp) return w;
        }
        return null;
    }

    /** After anything that can move the keyboard. */
    void update() {
        main.removeCallbacks(again);
        Rect keys = new Rect(), screen = windows.getMaximumWindowMetrics().getBounds();
        AccessibilityWindowInfo keyboard = field && ear != null ? keyboard(keys) : null;
        if (keyboard == null) {
            arrived = false;
            tries = 0;
            floating = null;
            hide();
            return;
        }
        boolean moves = keys.bottom > screen.bottom;
        if (!JOINS && moves && arrived) {
            hide();
            return;
        }
        arrived |= !moves;
        // With gestures Android keeps a strip of 48 dp free under the keys, with its own two buttons at the ends. With three buttons, or a keyboard
        // that floats, there is none, and the end of the keyboard's top row has to do.
        boolean swipes = Settings.Secure.getInt(service.getContentResolver(), "navigation_mode", 0) == 2, strip = swipes && screen.bottom - keys.bottom < 60 * dp;
        if (!strip && moves) return; // it is said again once the keyboard is there
        // On the way home the app gets smaller, and the keyboard with it. One that floats stays where it is.
        if (swipes && !strip) {
            long now = SystemClock.uptimeMillis();
            if (!keys.equals(floating)) {
                floating = keys;
                since = now;
            }
            if (now - since < 500) {
                if (host == null) hide();
                main.postDelayed(again, 500 - (now - since));
                return;
            }
        }
        if (strip) floating = null;
        int size = Math.round(48 * dp);
        // In the middle between the line for the swipe home and the globe.
        int x = Math.round(strip ? screen.right - 115 * dp : keys.right - 28 * dp) - size / 2, y = strip ? screen.bottom - size : keys.top;
        if (knob != null && place.x == x && place.y == y && (host == null || window == keyboard.getId())) return;
        AccessibilityNodeInfo root = JOINS && (knob == null || host != null) ? keyboard.getRoot() : null;
        if (root == null && JOINS && ++tries < 30) {
            main.postDelayed(again, 16);
            return;
        }
        if (place == null) {
            place = new WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            place.gravity = Gravity.TOP | Gravity.LEFT;
            place.setTitle("Relay Keyless");
        }
        place.x = x;
        place.y = y;
        boolean fresh = knob == null;
        if (fresh) {
            main.removeCallbacks(rest);
            ear.prepare(language());
            knob = new Knob();
            hand = new Hand(root == null);
        }
        knob.strip = strip;
        if (root != null) {
            Rect all = new Rect();
            root.getBoundsInScreen(all);
            // The keyboard may still be on its way up, so what counts is where the ring is in its window.
            join(keyboard.getId(), x - all.left, strip ? all.height() - size : keys.top - all.top, size);
        }
        if (fresh) windows.addView(hand, place);
        else windows.updateViewLayout(hand, place);
    }

    /** Puts the ring into the keyboard's window, or to another place in it. */
    private void join(int id, int x, int y, int size) {
        if (host == null) {
            Display screen = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            host = new SurfaceControlViewHost(service.createDisplayContext(screen), screen, (IBinder) null);
            host.setView(knob, size, size);
            surface = host.getSurfacePackage();
        }
        SurfaceControl ring = surface.getSurfaceControl();
        new SurfaceControl.Transaction().setPosition(ring, x, y).setLayer(ring, 10).setVisibility(ring, true).apply();
        if (window != id) service.attachAccessibilityOverlayToWindow(id, ring);
        window = id;
    }

    /** The keyboard away from its place, and since when it has not moved. */
    private Rect floating;
    private long since;
    private final Runnable again = this::update;

    /** What was said until the keyboard went away still counts. */
    void hide() {
        main.removeCallbacks(again);
        if (knob == null) return;
        stop();
        if (host != null) {
            new SurfaceControl.Transaction().reparent(surface.getSurfaceControl(), null).apply();
            surface.release();
            host.release();
        }
        host = null;
        surface = null;
        window = -1;
        windows.removeViewImmediate(hand);
        hand = null;
        knob = null;
        main.postDelayed(rest, KEPT);
    }

    /** It takes the taps, but shows nothing by itself: a tap on something in the keyboard's own window would close the keyboard. */
    private final class Hand extends FrameLayout {
        Hand(boolean holds) {
            super(service);
            if (holds) {
                addView(knob);
                // The keyboard is still on its way up.
                setAlpha(0);
                animate().alpha(1).setStartDelay(120).setDuration(150);
            }
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            says();
        }

        void says() {
            setContentDescription(ear != null && ear.listening() ? "Keyless: stop" : "Keyless: speak");
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            return knob != null && knob.touched(e);
        }

        /** For TalkBack, which taps in its own way. */
        @Override public boolean performClick() {
            super.performClick();
            if (ear == null) return false;
            if (ear.listening()) stop();
            else listen();
            return true;
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setClickable(true);
            i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            return action == AccessibilityNodeInfo.ACTION_CLICK ? performClick() : super.performAccessibilityAction(action, arguments);
        }
    }

    private final Runnable rest = new Runnable() {
        @Override public void run() {
            if (ear == null) return;
            if (ear.working()) main.postDelayed(this, KEPT);
            else ear.rest();
        }
    };

    // ---- Listening

    private void listen() {
        if (ear == null || ear.working() || ear.listening() || knob == null) return;
        if (!mayHear(service)) {
            Toast.makeText(service, "Allow Microphone for Relay in Settings first", Toast.LENGTH_LONG).show();
            return;
        }
        learn();
        learned = Packs.learned(service, everyday); // without those the user has taken out in Relay
        learned.english = english;
        learned.roman = roman;
        details = Packs.details(service);
        learned.names.own.addAll(details.names());
        goesOn = !lost && there(connection()) != null;
        if (!goesOn) ends = new Ends();
        boolean on = goesOn && !unwanted; // what was heard last, nobody wanted
        first = true;
        broke = unwanted = lost = false;
        said.setLength(0);
        before = null;
        near = new KeylessNear(prefs.getFloat(LEVEL, Float.NaN), prefs.getBoolean(NEAR, true));
        marks = !lines() ? null : goesOn && marks != null ? marks : new Marks();
        quiet(true);
        service.ring.listen();
        ear.start(language(), near, learned, lists, on, this);
        knob.changed();
    }

    private void stop() {
        if (ear == null || !ear.listening()) return;
        ear.stop();
        service.ring.stopListening();
        if (knob != null) knob.changed();
    }

    /** Stops without typing anything. */
    private void forget() {
        if (ear == null || !ear.listening()) return;
        unwanted = true;
        ear.stop();
        quiet(false);
        service.ring.heard(true);
        if (knob != null) knob.changed();
    }

    /** Music would be heard as well, so it pauses for that long. */
    private final AudioFocusRequest pause = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();

    private void quiet(boolean on) {
        AudioManager sound = service.getSystemService(AudioManager.class);
        if (on) sound.requestAudioFocus(pause);
        else sound.abandonAudioFocusRequest(pause);
    }

    @Override public void level(float loud) {
        if (ear == null || !ear.listening()) return;
        service.ring.voice(loud);
        if (knob != null) knob.voice(loud);
    }

    @Override public void text(String sentence, List<Learned.Place> places, String behind) {
        if (unwanted) return;
        learned.said.addAll(places);
        String s = details.mark(Slips.clean(sentence));
        if (first && goesOn) {
            // What is in the field now counts: the user may have changed the mark there, or gone elsewhere.
            String now = there(connection());
            if (now != null) ends.later(stood, now.strip(), behind);
            else {
                goesOn = false;
                ends = new Ends();
                if (marks != null) marks = new Marks();
            }
            s = ends.first(s);
        } else ends.know(behind);
        type(marks == null || s.isEmpty() ? s : marks.next(s));
    }

    private void type(String sentence) {
        if (sentence.isEmpty()) {
            ends.nothing();
            return;
        }
        InputMethod.AccessibilityInputConnection c = connection();
        String there = first ? goesOn ? there(c) : null : here(c) ? "" : null;
        boolean space = there != null, top = false;
        if (first) before = holds(c);
        if (there == null) {
            SurroundingText around = c == null ? null : c.getSurroundingText(1, 0, 0);
            int at = around == null ? 0 : around.getSelectionStart();
            top = at <= 0;
            space = at > 0 && !Character.isWhitespace(around.getText().charAt(at - 1));
        }
        // Nothing goes before a new line, and no empty line to the top of a field.
        boolean line = sentence.startsWith("\n");
        if (line && !space && top) sentence = sentence.substring(1);
        if (sentence.isEmpty()) return;
        String mark = mark();
        boolean on = ends.on();
        first = false;
        sentence = Proper.text(ends.next(sentence));
        if (roman != null) sentence = roman.text(sentence, on);
        sentence = learned.write(sentence);
        String whole = details.fill(sentence);
        boolean apart = !line && !broke;
        broke = sentence.endsWith("\n");
        if (said.length() > 0) said.append(mark).append(apart ? " " : "");
        said.append(whole);
        if (c == null) {
            lost = true;
            goesOn = false;
            return;
        }
        String all = (there == null ? "" : mark) + (space && apart ? " " : "") + whole;
        if (there != null && !all.startsWith(there)) {
            c.deleteSurroundingText(there.length(), 0);
            there = "";
        }
        c.commitText(there == null ? all : all.substring(there.length()), 1, null);
        last = (there == null ? "" : last) + all;
        last = last.substring(Math.max(0, last.length() - 12));
        stood = "";
        if (typed.length() > 0) typed.append(mark).append(" ");
        typed.append(Details.without(sentence));
    }

    private String mark() {
        return roman == null ? ends.mark() : ends.mark().replace('।', '.');
    }

    /** Whether the cursor is still behind the words that went in last. Not once the message was sent, or the user has gone elsewhere in it. */
    private boolean here(InputMethod.AccessibilityInputConnection c) {
        SurroundingText t = c == null ? null : c.getSurroundingText(12, 0, 0);
        if (t == null) return c != null;
        String now = t.getText().subSequence(0, Math.max(0, t.getSelectionStart())).toString();
        return !now.isEmpty() && (now.endsWith(last) || last.endsWith(now));
    }

    /** What is between the last words and the cursor: their mark, a space or nothing. Null once the cursor isn't behind them any more, or if the app doesn't tell. */
    private String there(InputMethod.AccessibilityInputConnection c) {
        SurroundingText t = c == null ? null : c.getSurroundingText(20, 0, 0);
        return t == null || t.getSelectionStart() < 0 || t.getSelectionStart() != t.getSelectionEnd() ? null : Ends.between(t.getText().subSequence(0, t.getSelectionStart()).toString(), last);
    }

    /** Whether the field takes more than one line. */
    private boolean lines() {
        InputMethod in = service.getInputMethod();
        EditorInfo e = in == null ? null : in.getCurrentInputEditorInfo();
        return e != null && (e.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT && (e.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
    }

    @Override public void done(boolean silent, String problem) {
        if (knob != null) knob.changed();
        if (unwanted) {
            if (ear != null) ear.forget(true);
            return;
        }
        String rest = marks == null ? "" : marks.rest();
        if (!rest.isEmpty()) type(rest);
        String mark = mark();
        InputMethod.AccessibilityInputConnection c = connection();
        if (!mark.isEmpty() && typed.length() > 0 && here(c)) {
            c.commitText(mark, 1, null);
            typed.append(mark);
            stood = mark;
        }
        if (said.length() > 0) said.append(mark);
        quiet(false);
        service.ring.heard(!first && problem == null);
        String wrong = problem != null ? problem : silent ? "Android gave Keyless only silence" : null;
        if (wrong != null) Toast.makeText(service, wrong, Toast.LENGTH_LONG).show();
        String all = said.toString().strip();
        if (lost) service.copyWords(all);
        else if (!all.isEmpty()) arrived(all, before, 3);
        if (near != null && said.length() > 0 && near.near() > -70) prefs.edit().putFloat(LEVEL, near.near()).apply();
        if (may && typed.length() > 0) {
            main.postDelayed(look, 500);
            return;
        }
        typed.setLength(0);
        if (ear != null) ear.forget(false);
    }

    /** Nothing that was said gets lost: what isn't in the field is on the clipboard. An app may need a moment to show it, and a message can be sent at once. */
    private void arrived(String words, String field, int looks) {
        main.postDelayed(() -> {
            InputMethod.AccessibilityInputConnection c = connection();
            String now = holds(c);
            if (c == null || now != null && !now.equals(field) && Learned.holds(now, words)) return;
            if (looks > 1) arrived(words, field, looks - 1);
            else service.copyWords(words);
        }, 200);
    }

    /** What is in the field around the cursor; null where an app doesn't tell. */
    private static String holds(InputMethod.AccessibilityInputConnection c) {
        SurroundingText t = c == null ? null : c.getSurroundingText(2000, 2000, 0);
        return t == null ? null : t.getText().toString();
    }

    // ---- Learning the words the user puts right

    /**
     * Looks at the field twice a second for half a minute. Once the user puts something right there may be more to come, so it goes on until nothing
     * has changed for twelve seconds, two minutes at most.
     */
    private final Runnable look = new Runnable() {
        @Override public void run() {
            still++;
            if (!see() || ++looks >= 240 || looks >= 60 && !edited || edited && still >= 24) learn();
            else main.postDelayed(this, 500);
        }
    };

    /** Keeps what the field holds now. False when it is empty: a message that was sent leaves it so, and what it held before is what counts. */
    private boolean see() {
        InputMethod.AccessibilityInputConnection c = connection();
        String now = holds(c);
        if (now == null || now.isBlank()) return false;
        if (!now.equals(held)) {
            still = 0;
            edited |= !held.isEmpty();
            held = now;
        }
        return true;
    }

    /** Only the words that were put right are kept, not the text around them. And it goes by how they were said, so the ear listens to them again. */
    private void learn() {
        main.removeCallbacks(look);
        List<Learned.Change> changes = List.of();
        if (typed.length() > 0 && !held.isEmpty()) {
            changes = learned.changes(typed.toString(), held);
            learned.look(typed.toString(), held);
            Packs.keep(service, learned);
        }
        if (!changes.isEmpty() && ear != null) {
            List<Learned.Change> all = changes;
            Learned by = learned;
            ear.again(sound -> by.judge(all, sound), () -> learned(all));
        } else if (ear != null) ear.forget(false);
        typed.setLength(0);
        held = "";
        looks = still = 0;
        edited = false;
    }

    /** By now the user may be speaking already, so this goes to what is used for that. */
    private void learned(List<Learned.Change> changes) {
        List<String> now = learned.learn(changes);
        Packs.keep(service, learned);
        // One time is not always enough. The user should know that it was seen.
        String says = now.isEmpty() ? "" : "Keyless will remember: " + String.join(", ", now);
        if (!learned.once.isEmpty()) says += (says.isEmpty() ? "" : "\n") + "Once more to remember: " + String.join(", ", learned.once);
        if (!says.isEmpty()) Toast.makeText(service, says, Toast.LENGTH_LONG).show();
    }

    /** Like the ring around the camera: thin at rest, and thicker from below with the voice. */
    private final class Knob extends View {
        /** The middle of the line and half its width in dp, how much wider it is while it listens, and how far the voice can push it. */
        private static final float RADIUS = 18, THIN = 0.9f, MORE = 0.6f, VOICE = 3.4f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Swell swell = new Swell();
        private final Drawable mic = service.getDrawable(R.drawable.ic_ring_mic).mutate(), square = service.getDrawable(R.drawable.ic_ring_stop).mutate();
        private final int slop = ViewConfiguration.get(service).getScaledTouchSlop();
        private float downX, downY;
        /** How loud it is, how much the ring is lit, and how far the arc is that runs while the last words are heard. */
        private float loud, lit, spin;
        private long downAt;
        private boolean began, left;
        boolean strip = true;

        Knob() {
            super(service);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private boolean on() {
            return ear != null && ear.listening();
        }

        private boolean busy() {
            return ear != null && ear.working() && !ear.listening() && !unwanted;
        }

        void changed() {
            if (hand != null) hand.says();
            if (!on()) loud = 0;
            invalidate();
        }

        void voice(float now) {
            loud = now;
            invalidate();
        }

        boolean touched(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = e.getRawX();
                    downY = e.getRawY();
                    downAt = e.getEventTime();
                    left = false;
                    // It listens from the first moment, so that nothing is lost whether it is a tap or held.
                    if (began = !on()) listen();
                }
                case MotionEvent.ACTION_MOVE -> {
                    // A swipe home that begins here is not a tap.
                    if (!left && e.getEventTime() - downAt < 400 && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > 2 * slop) {
                        left = true;
                        if (began) forget();
                    }
                }
                case MotionEvent.ACTION_CANCEL -> {
                    // Android has taken the finger for its own gesture. What was said while it was held for longer still counts.
                    if (left || !began) return true;
                    if (e.getEventTime() - downAt > 500) stop();
                    else forget();
                }
                case MotionEvent.ACTION_UP -> {
                    if (!left && (!began || e.getEventTime() - downAt > 500)) stop();
                }
            }
            return true;
        }

        @Override protected void onConfigurationChanged(Configuration c) {
            super.onConfigurationChanged(c);
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            boolean on = on(), busy = busy(), moves = ValueAnimator.areAnimatorsEnabled();
            float dt = swell.step(moves ? loud : 0, getDrawingTime()), goal = on || busy ? 1 : 0;
            // The strip has the colour of the keyboard, which follows the phone's dark theme.
            boolean dark = (service.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            int rest = dark ? 0xFF9DA0AC : 0xFF747780, bright = dark ? 0xFFE8EAED : 0xFF1F2024;
            lit = moves ? lit + (goal - lit) * (1 - (float) Math.exp(-14 * dt)) : goal;
            if (Math.abs(goal - lit) < 0.01f) lit = goal;
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(dp, dp);
            if (!strip) { // over whatever the keyboard has there
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(dark ? 0xFF26272E : 0xFFF1F2F7);
                c.drawCircle(0, 0, RADIUS + THIN + MORE + VOICE, paint);
            }
            paint.setColor(Color.rgb(mix(rest >> 16, bright >> 16), mix(rest >> 8, bright >> 8), mix(rest, bright)));
            float half = THIN + MORE * lit;
            if (busy && moves) {
                spin += dt * 420;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(2 * half);
                paint.setAlpha(70);
                c.drawCircle(0, 0, RADIUS, paint);
                paint.setAlpha(255);
                c.drawArc(-RADIUS, -RADIUS, RADIUS, RADIUS, spin - 90, 100, false, paint);
            } else {
                spin = 0;
                paint.setStyle(Paint.Style.FILL);
                c.drawPath(swell.ring(RADIUS, half, VOICE), paint);
            }
            Drawable d = on ? square : mic;
            d.setBounds(-100, -100, 100, 100);
            d.setTint(on || busy ? bright : dark ? 0xFFDFE1E8 : 0xFF44464F);
            c.scale(0.1f, 0.1f);
            d.draw(c);
            if (moves && (on || busy || swell.most() > 0 || lit != goal)) postInvalidateOnAnimation();
        }

        private int mix(int from, int to) {
            return Math.round((from & 255) + ((to & 255) - (from & 255)) * lit);
        }
    }
}
