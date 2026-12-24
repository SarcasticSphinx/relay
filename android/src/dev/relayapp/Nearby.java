package dev.relayapp;

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.util.Log;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Finds Macs with Relay on the same network, or close by over Bluetooth, while the share list is open. Used on the main thread. */
final class Nearby {
    private static final String TYPE = "_relay-share._tcp";

    static final class Mac {
        final String id, name;
        /** Proves to this phone alone that it is the paired Mac. */
        final String paired;
        final String[] addresses;
        final int port;
        /** For Bluetooth, in case there is no shared network; null when it was not found there. */
        final BluetoothDevice device;
        final int channel;

        Mac(String id, String name, String paired, String[] addresses, int port, BluetoothDevice device, int channel) {
            this.device = device;
            this.channel = channel;
            this.id = id;
            this.name = name;
            this.paired = paired;
            this.addresses = addresses;
            this.port = port;
        }
    }

    private final Context context;
    private final NsdManager nsd;
    private final Runnable onChange;
    private final Map<String, Mac> found = new HashMap<>();
    private final Map<String, NsdManager.ServiceInfoCallback> watched = new HashMap<>();
    /** Before Android 14, addresses are asked for one at a time. */
    private final ArrayDeque<NsdServiceInfo> unresolved = new ArrayDeque<>();
    private boolean resolving;
    private NsdManager.DiscoveryListener discovery;
    /** Over Bluetooth, by id. */
    private final Map<String, Mac> heard = new HashMap<>();
    private final Air.Finder air;

    Nearby(Context context, Runnable onChange) {
        this.context = context;
        this.onChange = onChange;
        nsd = context.getSystemService(NsdManager.class);
        air = new Air.Finder(context, (device, about) -> {
            heard.put(about.id(), new Mac(about.id(), about.name(), about.paired(), new String[0], 0, device, about.channel()));
            onChange.run();
        });
    }

    void start() {
        if (discovery != null) return;
        air.start();
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onStopDiscoveryFailed(String type, int error) {}

            @Override public void onStartDiscoveryFailed(String type, int error) {
                Log.w(PhoneLink.TAG, "looking for Macs: " + error);
            }

            @Override public void onServiceFound(NsdServiceInfo s) {
                onMain(() -> {
                    if (discovery == this) watch(s);
                });
            }

            @Override public void onServiceLost(NsdServiceInfo s) {
                onMain(() -> forget(s.getServiceName()));
            }
        };
        if (Old.TWELVE) nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        else nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, (android.net.Network) null, context.getMainExecutor(), discovery);
    }

    /** On Android 12, the answers come on another thread. */
    private void onMain(Runnable r) {
        if (Old.TWELVE) context.getMainExecutor().execute(r);
        else r.run();
    }

    void stop() {
        if (discovery == null) return;
        air.stop();
        try {
            nsd.stopServiceDiscovery(discovery);
        } catch (IllegalArgumentException ignored) { // it never started
        }
        discovery = null;
        unresolved.clear();
        if (Build.VERSION.SDK_INT >= 34) for (String name : new ArrayList<>(watched.keySet())) unwatch(name);
    }

    /** By name. */
    List<Mac> macs() {
        Map<String, Mac> byId = new HashMap<>(heard);
        for (Mac m : found.values()) {
            Mac h = heard.get(m.id);
            byId.put(m.id, h == null ? m : new Mac(m.id, m.name, m.paired, m.addresses, m.port, h.device, h.channel));
        }
        List<Mac> all = new ArrayList<>(byId.values());
        all.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return all;
    }

    /** A service has a name first; its address follows, and may change. */
    private void watch(NsdServiceInfo s) {
        if (Build.VERSION.SDK_INT < 34) {
            unresolved.add(s);
            resolve();
            return;
        }
        String name = s.getServiceName();
        if (watched.containsKey(name)) return;
        NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
            @Override public void onServiceInfoCallbackRegistrationFailed(int error) {
                watched.remove(name);
            }

            @Override public void onServiceUpdated(NsdServiceInfo now) {
                if (discovery == null) return;
                found(name, now, now.getHostAddresses());
            }

            @Override public void onServiceLost() {
                if (found.remove(name) != null) onChange.run();
            }

            @Override public void onServiceInfoCallbackUnregistered() {}
        };
        watched.put(name, callback);
        nsd.registerServiceInfoCallback(s, context.getMainExecutor(), callback);
    }

    private void found(String name, NsdServiceInfo s, List<InetAddress> at) {
        String[] addresses = at.stream().filter(a -> a instanceof Inet4Address).map(InetAddress::getHostAddress).toArray(String[]::new);
        String id = attribute(s, "id");
        if (addresses.length == 0 || id == null || !id.matches("[0-9a-f]{16}")) return;
        found.put(name, new Mac(id, NearbySession.clean(name), attribute(s, "p"), addresses, s.getPort(), null, 0));
        onChange.run();
    }

    /** Android 13 answers only one question at a time, and only once. */
    @SuppressWarnings("deprecation")
    private void resolve() {
        if (resolving || discovery == null || unresolved.isEmpty()) return;
        NsdServiceInfo s = unresolved.remove();
        NsdManager.DiscoveryListener during = discovery;
        resolving = true;
        NsdManager.ResolveListener answer = new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo now) {
                resolving = false;
                if (discovery == during && now.getHost() != null) found(s.getServiceName(), now, List.of(now.getHost()));
                resolve();
            }

            @Override public void onResolveFailed(NsdServiceInfo now, int error) {
                resolving = false;
                Log.w(PhoneLink.TAG, "the address of a Mac: " + error);
                resolve();
            }
        };
        if (Old.TWELVE) nsd.resolveService(s, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo now) {
                onMain(() -> answer.onServiceResolved(now));
            }

            @Override public void onResolveFailed(NsdServiceInfo now, int error) {
                onMain(() -> answer.onResolveFailed(now, error));
            }
        });
        else nsd.resolveService(s, context.getMainExecutor(), answer);
    }

    private void forget(String name) {
        unresolved.removeIf(s -> s.getServiceName().equals(name));
        if (Build.VERSION.SDK_INT >= 34) unwatch(name);
        if (found.remove(name) != null) onChange.run();
    }

    private void unwatch(String name) {
        NsdManager.ServiceInfoCallback c = watched.remove(name);
        if (c == null) return;
        try {
            nsd.unregisterServiceInfoCallback(c);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private static String attribute(NsdServiceInfo s, String key) {
        byte[] v = s.getAttributes().get(key);
        return v == null ? null : new String(v, StandardCharsets.UTF_8);
    }

    /** What the paired Mac announces, so that it is not listed twice. */
    static String pairedTag(byte[] key) {
        return tag("relay nearby paired", key);
    }

    /** The same for this phone. It is another one, so that nobody can tell from outside which phone and Mac belong together. */
    static String ownTag(byte[] key) {
        return tag("relay nearby paired phone", key);
    }

    private static String tag(String what, byte[] key) {
        try {
            return Crypto.hex(Arrays.copyOf(Crypto.sha256(what.getBytes(StandardCharsets.UTF_8), key), 8));
        } catch (GeneralSecurityException e) {
            return "";
        }
    }

    // ---- The keys kept with other Macs: those that always accept this phone, by the id they announce, and those this phone
    // always accepts, by the id of the key.

    static final class Kept {
        final String id, name;
        final byte[] key;

        Kept(String id, String name, byte[] key) {
            this.id = id;
            this.name = name;
            this.key = key;
        }
    }

    static final String RECEIVERS = "macs", SENDERS = "senders";

    static List<Kept> kept(SharedPreferences prefs, String list) {
        List<Kept> all = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(prefs.getString(list, "{}"));
            for (String id : (Iterable<String>) o::keys) {
                JSONObject m = o.getJSONObject(id);
                all.add(new Kept(id, m.getString("name"), Crypto.unhex(m.getString("key"))));
            }
        } catch (JSONException | IllegalArgumentException e) {
            Log.w(PhoneLink.TAG, "kept Macs: " + e.getClass().getSimpleName());
        }
        return all;
    }

    static byte[] keptKey(SharedPreferences prefs, String list, String id) {
        for (Kept k : kept(prefs, list)) if (k.id.equals(id)) return k.key;
        return null;
    }

    /** `key` null forgets it. */
    static synchronized void keep(SharedPreferences prefs, String list, String id, String name, byte[] key) {
        try {
            JSONObject o = new JSONObject();
            for (Kept k : kept(prefs, list)) if (!k.id.equals(id)) o.put(k.id, new JSONObject().put("name", k.name).put("key", Crypto.hex(k.key)));
            if (key != null) o.put(id, new JSONObject().put("name", name).put("key", Crypto.hex(key)));
            prefs.edit().putString(list, o.toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
