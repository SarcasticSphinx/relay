package dev.clipbridge;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Several connections over a single one that is not a network, such as a Bluetooth channel (see PROTOCOL.md): what a phone
 * and a Mac say to each other, and files if there is no faster way. Each one ends in an ordinary socket, so that everything
 * else works as over Wi-Fi. No Android classes, so it can be tested on the Mac.
 */
final class Mux implements Closeable {
    /** Small, because what waits in between looks as if it had arrived. */
    private static final int WAITING = 16 << 10, PACKET = 4 << 10;

    private final InputStream in;
    private final OutputStream out;
    private final Closeable channel;
    /** This side's ends, by number. */
    private final Map<Integer, Socket> open = new HashMap<>();
    /** Those that have no number yet, because nothing has gone through them. */
    private final Set<Socket> fresh = new HashSet<>();
    private int last;
    private boolean over;
    /** The first connection, for the talk. All others end with it. */
    final Socket talk;

    Mux(InputStream in, OutputStream out, Closeable channel) throws IOException {
        this.in = in;
        this.out = out;
        this.channel = channel;
        talk = add(0);
        thread(this::read);
    }

    /** A connection for a file. It leads to where the Mac hands it out or takes it. Null when there is no way any more. */
    Socket open() throws IOException {
        if (isOver()) return null;
        return add(-1);
    }

    private Socket add(int n) throws IOException {
        Socket theirs = new Socket(), ours = null;
        try (ServerSocket door = new ServerSocket()) {
            door.setReceiveBufferSize(WAITING);
            door.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 4);
            theirs.setSendBufferSize(WAITING);
            theirs.connect(door.getLocalSocketAddress(), 2000);
            door.setSoTimeout(2000);
            // Another app could have been quicker.
            while (ours == null || ours.getPort() != theirs.getLocalPort()) {
                if (ours != null) ours.close();
                ours = door.accept();
            }
            ours.setTcpNoDelay(true);
        } catch (IOException e) {
            theirs.close();
            throw e;
        }
        synchronized (this) {
            if (over) {
                ours.close();
                return theirs;
            }
            if (n < 0) fresh.add(ours);
            else open.put(n, ours);
        }
        Socket s = ours;
        thread(() -> write(n, s));
        return theirs;
    }

    /** From one socket to the channel. */
    private void write(int n, Socket s) {
        byte[] b = new byte[3 + PACKET];
        b[0] = (byte) n;
        try {
            InputStream from = s.getInputStream();
            for (int length; (length = from.read(b, 3, PACKET)) > 0; ) {
                if (n < 0) synchronized (out) {
                    // The number comes with the first bytes, because the Mac expects the numbers in order.
                    synchronized (this) {
                        if (!fresh.remove(s)) break;
                        n = last = last % 255 + 1;
                        open.put(n, s);
                    }
                    b[0] = (byte) n;
                    send(b, length);
                } else send(b, length);
            }
        } catch (IOException ignored) {
        }
        if (n < 0) {
            synchronized (this) {
                fresh.remove(s);
            }
            shut(s);
            return;
        }
        boolean told;
        synchronized (this) {
            told = !open.remove(n, s);
        }
        if (!told) try {
            send(new byte[] {(byte) n, 0, 0}, 0);
        } catch (IOException ignored) {
        }
        shut(s);
        if (n != 0) return;
        // The Mac hangs up once it has heard that. Closing at once could lose the last words.
        for (int i = 0; i < 20 && !told && !isOver(); i++) sleep();
        close();
    }

    private void send(byte[] b, int length) throws IOException {
        b[1] = (byte) (length >> 8);
        b[2] = (byte) length;
        synchronized (out) {
            out.write(b, 0, 3 + length);
            out.flush();
        }
    }

    /** From the channel to the sockets. */
    private void read() {
        try {
            DataInputStream from = new DataInputStream(in);
            while (true) {
                int n = from.readUnsignedByte();
                byte[] b = new byte[from.readUnsignedShort()];
                from.readFully(b);
                Socket s;
                synchronized (this) {
                    s = b.length == 0 ? open.remove(n) : open.get(n);
                }
                if (s != null) try {
                    if (b.length > 0) s.getOutputStream().write(b);
                    else s.shutdownOutput();
                } catch (IOException ignored) { // nobody reads there any more
                }
                if (n == 0 && b.length == 0) break;
            }
        } catch (IOException ignored) {
        }
        close();
    }

    synchronized boolean isOver() {
        return over;
    }

    @Override public void close() {
        List<Socket> all;
        synchronized (this) {
            if (over) return;
            over = true;
            all = new ArrayList<>(open.values());
            all.addAll(fresh);
            open.clear();
            fresh.clear();
        }
        shut(channel);
        // What has arrived can still be read.
        for (Socket s : all) try {
            s.shutdownOutput();
        } catch (IOException e) {
            shut(s);
        }
    }

    private static void shut(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }

    private static void thread(Runnable work) {
        Thread t = new Thread(work);
        t.setDaemon(true);
        t.start();
    }

    private static void sleep() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException ignored) {
        }
    }
}
