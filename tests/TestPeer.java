package dev.clipbridge;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/** Runs the phone's real Link over stdin/stdout. Every command is answered with zero or more lines, then DONE. */
public class TestPeer {
    static byte[] key;
    static boolean allow = true;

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
                case "NAME_OF": out.println("SAFE " + hex.formatHex(FileWire.safeName(new String(hex.parseHex(w[1]), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8))); break;
                case "PUT": case "GET": // port, id, key, size, path
                    try (java.net.Socket s = new java.net.Socket("127.0.0.1", Integer.parseInt(w[1]))) {
                        s.setSoTimeout(4000);
                        long size = Long.parseLong(w[4]);
                        if (w[0].equals("PUT")) try (InputStream f = new FileInputStream(w[5])) { FileWire.put(s, hex.parseHex(w[2]), hex.parseHex(w[3]), f, size, n -> {}); }
                        else try (OutputStream f = new FileOutputStream(w[5])) { FileWire.get(s, hex.parseHex(w[2]), hex.parseHex(w[3]), f, size, f::close, n -> {}); }
                        out.println("OK");
                    } catch (Exception e) { out.println("ERR"); }
                    break;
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
