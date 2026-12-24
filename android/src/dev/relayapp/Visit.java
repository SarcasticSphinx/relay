package dev.relayapp;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.net.ConnectException;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Asks a Mac this phone is not paired with to take some files, and hands them over once its user has accepted. */
final class Visit {
    /** All on the main thread, and nothing after `cancel`. */
    interface Screen {
        /** Both screens show the code; the user compares them. */
        void onCode(String code);
        void onProblem(String message);
        /** The files are on their way; `Files` has them now. */
        void onSent();
    }

    private final ClipService service;
    private final Nearby.Mac mac;
    private final List<Files.Item> items;
    private final Screen screen;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CountDownLatch confirmed = new CountDownLatch(1);
    private volatile boolean over;
    private volatile NearbyWire wire;

    Visit(ClipService service, Nearby.Mac mac, List<Files.Item> items, Screen screen) {
        this.service = service;
        this.mac = mac;
        this.items = items;
        this.screen = screen;
    }

    void start() {
        new Thread(this::run).start();
    }

    /** The user says that the Mac shows the same code. */
    void confirm() {
        confirmed.countDown();
    }

    /** Before the files are on their way. */
    void cancel() {
        over = true;
        confirmed.countDown();
        NearbyWire w = wire;
        if (w != null) new Thread(() -> close(w)).start();
    }

    private void run() {
        NearbyWire w = null;
        Mux air = null;
        boolean handedOver = false;
        try {
            Socket s = null;
            try {
                s = service.files.connect(mac.addresses, mac.port);
            } catch (ConnectException e) {
                Log.i(PhoneLink.TAG, "nearby Mac: " + e);
            }
            if (s == null && mac.device != null) {
                air = Air.call(service, mac.device, mac.channel);
                s = air.talk;
            }
            if (s == null) {
                problem("Couldn’t reach " + mac.name + ". Try again, or open Relay on it first.");
                return;
            }
            SharedPreferences prefs = service.prefs();
            w = wire = new NearbyWire(s, Nearby.keptKey(prefs, Nearby.RECEIVERS, mac.id));
            if (over) return;
            String code = w.code;
            if (code == null) confirmed.countDown();
            else tell(() -> screen.onCode(code));
            long size = 0;
            for (Files.Item f : items) size += f.size;
            int answer = w.offer(items.size(), size, service.deviceName());
            String no = switch (answer) {
                case NearbyWire.ACCEPT, NearbyWire.ALWAYS -> null;
                case NearbyWire.FULL -> "There isn’t enough space on " + mac.name;
                case NearbyWire.BUSY -> mac.name + " is busy. Try again in a moment.";
                default -> mac.name + " didn’t accept";
            };
            if (no != null) {
                problem(no);
                return;
            }
            if (!confirmed.await(80, TimeUnit.SECONDS)) {
                problem("The code wasn’t confirmed, so nothing was sent.");
                return;
            }
            if (over) return;
            List<NearbyWire.Item> names = new ArrayList<>();
            for (Files.Item f : items) names.add(new NearbyWire.Item(f.id, f.key, f.name, f.size));
            byte[][] own = {{Direct.MADE}};
            w.announce(names, air == null ? null : () -> own[0] = service.direct.forVisitor());
            if (air != null && w.addresses.length == 0) {
                problem(service.direct.advice(own[0][0]));
                return;
            }
            // A Mac that asked again has forgotten this phone.
            if (answer == NearbyWire.ALWAYS) Nearby.keep(prefs, Nearby.RECEIVERS, mac.id, mac.name, w.keep);
            else if (code != null) Nearby.keep(prefs, Nearby.RECEIVERS, mac.id, mac.name, null);
            Files.Batch batch = new Files.Batch(mac.name, air == null ? mac.addresses : w.addresses, w.port, w, air);
            w = null; // `Files` closes it
            handedOver = true;
            main.post(() -> {
                // The user may have turned Relay's access off and on in the meantime.
                boolean gone = ClipService.instance != service;
                if (gone && !over) screen.onProblem("Couldn’t send to " + mac.name + ". Try again.");
                if (over || gone) service.files.end(batch, true);
                else {
                    service.files.send(items, batch);
                    Targets.update(service);
                    Targets.used(service, mac.id);
                    screen.onSent();
                }
            });
        } catch (IOException | GeneralSecurityException | RuntimeException | InterruptedException e) {
            Log.w(PhoneLink.TAG, "nearby Mac: " + e);
            problem("Couldn’t send to " + mac.name + ". Try again.");
        } finally {
            if (w != null) {
                close(w);
                if (air != null) main.post(service.direct::endVisit);
            } else if (air != null && !handedOver) air.close();
        }
    }

    private void problem(String message) {
        tell(() -> screen.onProblem(message));
    }

    private void tell(Runnable what) {
        main.post(() -> {
            if (!over) what.run();
        });
    }

    private static void close(NearbyWire w) {
        try {
            w.close();
        } catch (IOException ignored) {
        }
    }
}
