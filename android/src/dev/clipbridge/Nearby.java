package dev.clipbridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Finds Macs with Relay on the same network while the share list is open. Used on the main thread. */
final class Nearby {
    private static final String TYPE = "_relay-share._tcp";

    static final class Mac {
        final String id, name;
        /** Proves to this phone alone that it is the paired Mac. */
        final String paired;
        final String[] addresses;
        final int port;

        Mac(String id, String name, String paired, String[] addresses, int port) {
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
    private NsdManager.DiscoveryListener discovery;

    Nearby(Context context, Runnable onChange) {
        this.context = context;
        this.onChange = onChange;
        nsd = context.getSystemService(NsdManager.class);
    }

    void start() {
        if (discovery != null) return;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onStopDiscoveryFailed(String type, int error) {}

            @Override public void onStartDiscoveryFailed(String type, int error) {
                Log.w(PhoneLink.TAG, "looking for Macs: " + error);
            }

            @Override public void onServiceFound(NsdServiceInfo s) {
                if (discovery == this) watch(s);
            }

            @Override public void onServiceLost(NsdServiceInfo s) {
                forget(s.getServiceName());
            }
        };
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, (android.net.Network) null, context.getMainExecutor(), discovery);
    }

    void stop() {
        if (discovery == null) return;
        try {
            nsd.stopServiceDiscovery(discovery);
        } catch (IllegalArgumentException ignored) { // it never started
        }
        discovery = null;
        for (String name : new ArrayList<>(watched.keySet())) unwatch(name);
    }

    /** By name. */
    List<Mac> macs() {
        List<Mac> all = new ArrayList<>(found.values());
        all.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return all;
    }

    /** A service has a name first; its address follows, and may change. */
    private void watch(NsdServiceInfo s) {
        String name = s.getServiceName();
        if (watched.containsKey(name)) return;
        NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
            @Override public void onServiceInfoCallbackRegistrationFailed(int error) {
                watched.remove(name);
            }

            @Override public void onServiceUpdated(NsdServiceInfo now) {
                if (discovery == null) return;
                String[] addresses = now.getHostAddresses().stream().filter(a -> a instanceof Inet4Address).map(InetAddress::getHostAddress).toArray(String[]::new);
                String id = attribute(now, "id");
                if (addresses.length == 0 || id == null || !id.matches("[0-9a-f]{16}")) return;
                found.put(name, new Mac(id, NearbySession.clean(name), attribute(now, "p"), addresses, now.getPort()));
                onChange.run();
            }

            @Override public void onServiceLost() {
                if (found.remove(name) != null) onChange.run();
            }

            @Override public void onServiceInfoCallbackUnregistered() {}
        };
        watched.put(name, callback);
        nsd.registerServiceInfoCallback(s, context.getMainExecutor(), callback);
    }

    private void forget(String name) {
        unwatch(name);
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
            return HexFormat.of().formatHex(Arrays.copyOf(Crypto.sha256(what.getBytes(StandardCharsets.UTF_8), key), 8));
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
                all.add(new Kept(id, m.getString("name"), HexFormat.of().parseHex(m.getString("key"))));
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
            for (Kept k : kept(prefs, list)) if (!k.id.equals(id)) o.put(k.id, new JSONObject().put("name", k.name).put("key", HexFormat.of().formatHex(k.key)));
            if (key != null) o.put(id, new JSONObject().put("name", name).put("key", HexFormat.of().formatHex(key)));
            prefs.edit().putString(list, o.toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
