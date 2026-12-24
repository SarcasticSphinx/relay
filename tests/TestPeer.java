package dev.relayapp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/** Runs the phone's real Link over stdin/stdout. Every command is answered with zero or more lines, then DONE. */
public class TestPeer {
    static byte[] key;
    static boolean allow = true;

    /** Like the app, which only ends the talk and lets the channel close by itself after the last words. */
    record Line(Mux mux) implements Closeable {
        public void close() {
            try { for (int i = 0; mux != null && !mux.isOver() && i < 40; i++) Thread.sleep(100); } catch (InterruptedException ignored) {}
        }
    }

    /** With a network that starts with “air”, everything goes over one channel, as over Bluetooth. With “airnet” the phone makes a network for the files. */
    static Mux air(String network, java.net.Socket s) throws IOException {
        if (!network.startsWith("air")) return null;
        if (network.equals("airlost")) new Thread(() -> {
            try { Thread.sleep(700); s.close(); } catch (Exception ignored) {}
        }).start();
        InputStream in = s.getInputStream();
        // Bluetooth is much slower than this computer, and hands over little at a time.
        return new Mux(new FilterInputStream(in) {
            @Override public int read(byte[] b, int at, int n) throws IOException { return super.read(b, at, Math.min(n, 700)); }
        }, s.getOutputStream(), s);
    }

    static NearbySession.OwnNetwork own(String network) {
        if (!network.startsWith("air")) return null;
        return () -> network.equals("airnet") ? "\0DIRECT-ab-Relay\nsecret23".getBytes(StandardCharsets.US_ASCII) : new byte[] {1};
    }

    /** Where files go: over the network if there is one, otherwise over the channel. */
    static Network files(NearbySession s, Mux air, String network) throws IOException {
        return new Network(s.port, s.addresses.length == 0 && air != null ? air : null, air != null ? "good" : network);
    }

    /** port, kept key or -, network, whether the user says the code matches, then the paths */
    static void nearby(String[] w, PrintStream out, HexFormat hex) {
        try (Network net = new Network(Integer.parseInt(w[1]), "good"); java.net.Socket s = net.connect(); Line line = new Line(air(w[3], s)); NearbyWire n = new NearbyWire(line.mux != null ? line.mux.talk : s, w[2].equals("-") ? null : hex.parseHex(w[2]))) {
            out.println("NCODE " + n.code);
            java.util.List<NearbyWire.Item> items = new java.util.ArrayList<>();
            long all = 0;
            for (int i = 5; i < w.length; i++) {
                File f = new File(w[i]);
                items.add(new NearbyWire.Item(Crypto.random(4), Crypto.random(32), f.getName(), f.length()));
                all += f.length();
            }
            int answer = n.offer(items.size(), w[4].equals("lie") ? 10 : all, "Sam's Pixel");
            out.println("ANSWER " + answer);
            if (answer == NearbyWire.ALWAYS) out.println("KEEP " + hex.formatHex(n.keep));
            if (answer > NearbyWire.ALWAYS || w[4].equals("no")) return;
            n.announce(items, own(w[3]));
            out.println("PLACE " + String.join(",", n.addresses));
            try (Network files = files(n, line.mux, w[3])) {
                if (w[4].equals("watch")) { out.println("STOPPED " + n.stopped()); return; }
                if (w[4].equals("cancel")) { n.cancel(); Thread.sleep(300); }
                for (int i = 0; i < items.size(); i++) {
                    NearbyWire.Item f = items.get(i);
                    FileWire one = new FileWire(f.id(), f.key(), f.size(), files::connect, x -> {});
                    one.still = 1000;
                    one.eager = 4000;
                    one.patience = 5000;
                    try (FileInputStream in = new FileInputStream(w[5 + i])) { if (!one.put(in.getChannel())) throw new IOException("not reached"); }
                }
            }
            out.println("OK");
        } catch (Exception e) { out.println("ERR"); }
    }

    static java.net.ServerSocket door;

    /** Receives from a Mac: kept key or -, the user's answer, network, what the user does, then the folder */
    static void host(String[] w, PrintStream out, HexFormat hex) {
        byte[] kept = w[1].equals("-") ? null : hex.parseHex(w[1]);
        try (java.net.Socket s = door.accept(); Line line = new Line(air(w[3], s)); GuestWire g = new GuestWire(line.mux != null ? line.mux.talk : s, id -> {
            try {
                return kept != null && java.util.Arrays.equals(id, NearbySession.id(kept)) ? kept : null;
            } catch (java.security.GeneralSecurityException e) { return null; }
        })) {
            out.println("NCODE " + g.code);
            out.println("OFFER " + g.count + " " + g.size + " " + g.mac);
            if (w[4].equals("think")) {
                boolean gone = false;
                for (int i = 0; i < 20 && !gone; i++) gone = g.gone(100);
                out.println("GONE " + gone);
                if (gone) return;
            }
            int answer = Integer.parseInt(w[2]);
            g.answer(answer);
            if (answer > NearbySession.ALWAYS) return;
            java.util.List<NearbySession.Item> items = g.files(own(w[3]));
            out.println("PLACE " + String.join(",", g.addresses));
            if (answer == NearbySession.ALWAYS) out.println("KEEP " + hex.formatHex(g.keep));
            if (w[4].equals("watch")) { out.println("STOPPED " + g.stopped()); return; }
            try (Network net = files(g, line.mux, w[3])) {
                for (NearbySession.Item f : items) {
                    if (w[4].equals("cancel") && f != items.get(0)) { g.cancel(); break; }
                    if (w[4].equals("fail")) { g.failed(); break; }
                    FileWire one = new FileWire(f.id(), f.key(), f.size(), net::connect, x -> {});
                    one.still = 1000;
                    one.eager = 4000;
                    one.patience = 5000;
                    try (OutputStream o = new FileOutputStream(new File(w[5], f.name()))) { if (!one.get(o, o::close)) throw new IOException("not reached"); }
                    g.saved(f.id());
                }
            }
            out.println("OK");
        } catch (Exception e) { out.println("ERR"); }
    }

    /** A network that is good, or takes a while to work (“late”), or cuts or freezes every connection after about 3 MB (or, as in “cut:90”, 90 MB),
     *  or freezes the first one just before the end of a file of 2 MB (“end”). */
    static final class Network implements Closeable {
        final int port;
        final String kind;
        int connections;
        final java.util.List<Thread> passing = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        final java.util.List<Closeable> open = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        final long most;
        volatile boolean greeted;

        /** Over this channel instead, if there is one. */
        final Mux air;

        Network(int port, String kind) {
            this(port, null, kind);
        }

        Network(int port, Mux air, String kind) {
            this.air = air;
            String[] k = kind.split(":");
            this.port = port;
            this.kind = k[0];
            most = k.length > 1 ? Long.parseLong(k[1]) * 1_000_000 : 3_000_000;
        }

        synchronized java.net.Socket connect() throws IOException {
            connections++;
            if (air != null) return air.open();
            if (kind.equals("nowhere")) return null;
            // Nothing answers, then the Mac refuses, then it works, for every file.
            if (kind.equals("late") && connections % 3 == 1) return null;
            if (kind.equals("late") && connections % 3 == 2) throw new java.net.ConnectException("refused");
            if (kind.equals("good") || kind.equals("late")) return new java.net.Socket("127.0.0.1", port);
            java.net.ServerSocket door = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
            java.net.Socket phone = new java.net.Socket(door.getInetAddress(), door.getLocalPort()), side = door.accept();
            door.close();
            java.net.Socket mac = new java.net.Socket("127.0.0.1", port);
            open.add(side); open.add(mac);
            java.util.concurrent.atomic.AtomicLong left = new java.util.concurrent.atomic.AtomicLong(!kind.equals("end") ? most + connections * 77_777L : connections == 1 ? 1_940_000 : Long.MAX_VALUE);
            pass(side, mac, left);
            pass(mac, side, left);
            return phone;
        }

        void pass(java.net.Socket from, java.net.Socket to, java.util.concurrent.atomic.AtomicLong left) {
            Thread t = new Thread(() -> {
                byte[] b = new byte[50_000];
                try {
                    for (int n; (n = from.getInputStream().read(b)) > 0; ) {
                        if (kind.equals("old") && !greeted && (b[9] & 0x80) != 0) break; // an older Relay on the Mac hangs up
                        greeted = true;
                        if (kind.equals("slow")) Thread.sleep(n / 1500);
                        if (left.addAndGet(-n) < 0) {
                            if (kind.equals("freeze") || kind.equals("end")) return; // open, but nothing arrives any more
                            break;
                        }
                        to.getOutputStream().write(b, 0, n);
                    }
                } catch (IOException | InterruptedException ignored) {}
                if (kind.equals("end") && left.get() < 0) return; // not even that the other side has hung up
                try { from.close(); to.close(); } catch (IOException ignored) {}
            });
            t.setDaemon(true);
            passing.add(t);
            t.start();
        }

        /** As in a real network, what was sent before the end still arrives. */
        public void close() throws IOException {
            try { for (Thread t : passing.toArray(new Thread[0])) t.join(1000); } catch (InterruptedException ignored) {}
            for (Closeable c : open.toArray(new Closeable[0])) c.close();
        }
    }

    public static void main(String[] a) throws Exception {
        PrintStream out = new PrintStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 1 << 16), false, "US-ASCII");
        HexFormat hex = HexFormat.of();
        Frames frames = new Frames();
        Link link = new Link(new Link.Host() {
            public void send(byte[] m) { for (byte[] p : Frames.split(m, 180)) out.println("P " + hex.formatHex(p)); }
            public void applyClip(String t) { out.println("CLIP " + hex.formatHex(t.getBytes(StandardCharsets.UTF_8))); }
            public void applyPicture(byte[] p) { out.println("PIC " + hex.formatHex(p)); }
            public void pictureDelivered(int n, long ms) { out.println("DELIVERED " + n); }
            public void onFileMessage(byte t, byte[] b) { out.println("FILE " + t + " " + hex.formatHex(b)); }
            public void ring(boolean on) { out.println("RING " + on); }
            public String deviceName() { return "  Sam's Pixel "; }
            public void macName(String n) { out.println("NAME " + hex.formatHex(n.getBytes(StandardCharsets.UTF_8))); }
            public byte[] loadKey() { return key; }
            public void saveKey(byte[] k) { key = k; }
            public boolean pairingAllowed() { return allow; }
            public void showCode(String c) { out.println("CODE " + c); }
            public void stateChanged() {}
        });
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        for (String line; (line = in.readLine()) != null; ) {
            String[] w = line.split(" ", -1); // keeps an empty last word
            switch (w[0]) {
                case "P": byte[] m = frames.add(hex.parseHex(w[1])); if (m != null) link.onMessage(m); break;
                case "COPY": link.localCopy(new String(hex.parseHex(w[1]), StandardCharsets.UTF_8)); break;
                case "PICTURE": link.localPicture(hex.parseHex(w[1])); break;
                case "SHARE": link.share(null, hex.parseHex(w[1])); break;
                case "MORE": link.sendMore(); break;
                case "FILEMSG": out.println("SENT " + link.sendFileMessage(Byte.parseByte(w[1]), hex.parseHex(w[2]))); break;
                case "ABOUT": // what the Mac says about itself, and back
                    About b = About.of(hex.parseHex(w[1]));
                    out.println(b == null ? "ABOUT null" : "ABOUT " + b.channel() + " " + b.id() + " " + b.paired() + " " + hex.formatHex(b.name().getBytes(StandardCharsets.UTF_8)) + " " + hex.formatHex(b.bytes()));
                    break;
                case "NAME_OF": out.println("SAFE " + hex.formatHex(FileWire.safeName(new String(hex.parseHex(w[1]), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8))); break;
                case "PUT": case "GET": // port, id, key, size, path, how the network behaves
                    long[] ahead = {0, 0, 0};
                    boolean put = w[0].equals("PUT");
                    try (Network net = new Network(Integer.parseInt(w[1]), w.length > 6 ? w[6] : "good")) {
                        FileWire f = new FileWire(hex.parseHex(w[2]), hex.parseHex(w[3]), Long.parseLong(w[4]), net::connect, n -> {
                            // What the phone shows as sent has to be on the Mac.
                            if (put) ahead[0] = Math.max(ahead[0], n - new java.io.File(w[7]).length());
                            if (n > ahead[1]) ahead[2]++;
                            ahead[1] = n;
                        });
                        f.still = 1000;
                        f.saving = 3000;
                        f.patience = 5000;
                        boolean reached;
                        if (w[0].equals("PUT")) try (FileInputStream i = new FileInputStream(w[5])) { reached = f.put(i.getChannel()); }
                        else try (OutputStream o = new FileOutputStream(w[5])) { reached = f.get(o, o::close); }
                        out.println(reached ? "OK" : "NONE");
                        out.println("CONNECTIONS " + net.connections);
                        out.println("SHOWN " + ahead[0] + " " + ahead[1] + " " + ahead[2]);
                    } catch (Exception e) { out.println("ERR"); }
                    break;
                case "NEARBY": nearby(w, out, hex); break;
                case "OPEN": door = new java.net.ServerSocket(0); out.println("PORT " + door.getLocalPort()); break;
                case "HOST": host(w, out, hex); break;
                case "CODE": link.sendCode(w[1]); break;
                case "STATUS": link.setStatus(Integer.parseInt(w[1]), w[2].equals("1"), w[3].equals("1")); break;
                case "FINDABLE": link.setMacFindable(w[1].equals("1")); break;
                case "CONFIRM": link.confirmPairing(w[1].equals("1")); break;
                case "ALLOW": allow = w[1].equals("1"); break;
                case "DISCONNECT": frames.reset(); link.disconnected(); break;
                case "BADKEY": key = new byte[32]; break;
                case "SECURE": out.println("SECURE " + link.isSecure()); break;
            }
            out.println("DONE");
            out.flush();
        }
    }
}
