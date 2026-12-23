package dev.clipbridge;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Bluetooth between a phone and a Mac that are not paired, for when they share no network (see PROTOCOL.md): being found,
 * finding, and one channel that carries everything until there is something faster.
 */
@SuppressLint("MissingPermission")
final class Air {
    private static final String TAG = PhoneLink.TAG;
    private static final UUID PHONES = UUID.fromString("7B1E0005-5C0A-4B7E-9D43-C11BB21D6E01"),
            MACS = UUID.fromString("7B1E0006-5C0A-4B7E-9D43-C11BB21D6E01"), ABOUT = UUID.fromString("7B1E0007-5C0A-4B7E-9D43-C11BB21D6E01");

    /** The number for companies that have none. What follows is Relay's own. */
    private static final int NOBODY = 0xffff;

    private Air() {}

    private static BluetoothManager manager(Context c) {
        return c.getSystemService(BluetoothManager.class);
    }

    private static boolean ready(Context c) {
        BluetoothAdapter a = manager(c).getAdapter();
        return a != null && a.isEnabled() && PhoneLink.permitted(c);
    }

    /** What both sides need to talk quickly: Bluetooth is slow enough. It costs battery, so only while the channel is open. */
    private static BluetoothGatt hurry(Context context, BluetoothDevice d) {
        return d.connectGatt(context, false, new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
                if (state != BluetoothProfile.STATE_CONNECTED) return;
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
            }
        }, BluetoothDevice.TRANSPORT_LE);
    }

    private static Mux open(Context context, BluetoothSocket s) throws IOException {
        BluetoothGatt pace = hurry(context, s.getRemoteDevice());
        try {
            return new Mux(s.getInputStream(), s.getOutputStream(), () -> {
                if (pace != null) pace.close();
                s.close();
            });
        } catch (IOException e) {
            if (pace != null) pace.close();
            s.close();
            throw e;
        }
    }

    /** Calls a Mac that was found. Waits, so not on the main thread. */
    static Mux call(Context context, BluetoothDevice mac, int channel) throws IOException {
        BluetoothSocket s = mac.createInsecureL2capChannel(channel); // the talk is encrypted by itself
        try {
            s.connect();
        } catch (IOException e) {
            s.close();
            throw e;
        }
        return open(context, s);
    }

    /** Lets Macs nearby find this phone and call it. Used on the main thread; visitors come on their own. */
    static final class Host {
        private final Context context;
        private final BiConsumer<Mux, String> visitor;
        private final byte[] about, partner;
        private final BluetoothServerSocket door;
        private final BluetoothGattServer server;

        /** `visitor` gets the connection and what tells the Mac apart from others. */
        static Host start(Context context, String id, String paired, String name, BiConsumer<Mux, String> visitor) {
            if (!ready(context)) return null;
            try {
                return new Host(context, id, paired, name, visitor);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "can't be found over Bluetooth: " + e);
                return null;
            }
        }

        private Host(Context context, String id, String paired, String name, BiConsumer<Mux, String> visitor) throws IOException {
            this.context = context;
            this.visitor = visitor;
            door = manager(context).getAdapter().listenUsingInsecureL2capChannel();
            About a = new About(door.getPsm(), id, paired, name);
            about = a.bytes();
            partner = a.partner();
            server = manager(context).openGattServer(context, new Answers());
            if (server == null) {
                door.close();
                throw new IOException("no server");
            }
            BluetoothGattService s = new BluetoothGattService(PHONES, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            s.addCharacteristic(new BluetoothGattCharacteristic(ABOUT, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ));
            server.addService(s);
            new Thread(this::welcome).start();
        }

        private void welcome() {
            while (true) {
                BluetoothSocket s;
                try {
                    s = door.accept();
                } catch (IOException e) {
                    return;
                }
                Log.i(TAG, "a Mac calls over Bluetooth");
                try {
                    visitor.accept(open(context, s), s.getRemoteDevice().getAddress());
                } catch (IOException e) {
                    Log.i(TAG, "a Mac over Bluetooth: " + e);
                }
            }
        }

        private final class Answers extends BluetoothGattServerCallback {
            @Override public void onServiceAdded(int status, BluetoothGattService s) {
                BluetoothLeAdvertiser a = manager(context).getAdapter().getBluetoothLeAdvertiser();
                if (a != null) a.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).setTimeout(0).build(),
                        // Its own Mac leaves it alone: a second connection between the same two only disturbs the first.
                        new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(PHONES)).addManufacturerData(NOBODY, partner).build(), shown);
            }

            @Override public void onCharacteristicReadRequest(BluetoothDevice d, int id, int offset, BluetoothGattCharacteristic c) {
                boolean ok = ABOUT.equals(c.getUuid()) && offset <= about.length;
                server.sendResponse(d, id, ok ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE, offset,
                        ok ? Arrays.copyOfRange(about, offset, about.length) : null);
            }
        }

        private final AdvertiseCallback shown = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings s) {
                Log.i(TAG, "can be found over Bluetooth");
            }

            @Override public void onStartFailure(int error) {
                Log.w(TAG, "can't be found over Bluetooth: " + error);
            }
        };

        /** Those already here stay. */
        void stop() {
            try {
                door.close();
                BluetoothLeAdvertiser a = manager(context).getAdapter().getBluetoothLeAdvertiser();
                if (a != null) a.stopAdvertising(shown);
                server.close();
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "stop being found: " + e);
            }
        }
    }

    /** Finds Macs that can be found right now. Android ties this to the same permission as a network of its own. On the main thread. */
    static final class Finder {
        interface Found {
            void mac(BluetoothDevice device, About about);
        }

        private final Context context;
        private final Found found;
        private final Handler main = new Handler(Looper.getMainLooper());
        /** Asked one after the other, because Android is bad at several at once. */
        private final ArrayDeque<BluetoothDevice> waiting = new ArrayDeque<>();
        private final Set<BluetoothDevice> known = new HashSet<>();
        private final Map<BluetoothDevice, Integer> tries = new HashMap<>();
        private BluetoothLeScanner scanner;
        private BluetoothGatt asking;
        private final Runnable tooLong = () -> asked(asking, null);

        Finder(Context context, Found found) {
            this.context = context;
            this.found = found;
        }

        void start() {
            if (scanner != null || !ready(context) || !Direct.allowed(context)) return;
            scanner = manager(context).getAdapter().getBluetoothLeScanner();
            if (scanner == null) return;
            try {
                scanner.startScan(List.of(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(MACS)).build()),
                        new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), seen);
            } catch (RuntimeException e) {
                Log.w(TAG, "looking for Macs over Bluetooth: " + e);
                scanner = null;
            }
        }

        void stop() {
            main.removeCallbacks(tooLong);
            if (scanner != null) try {
                scanner.stopScan(seen);
            } catch (RuntimeException ignored) { // Bluetooth was turned off
            }
            scanner = null;
            waiting.clear();
            if (asking != null) asking.close();
            asking = null;
        }

        private final ScanCallback seen = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                if (scanner == null || !known.add(r.getDevice())) return;
                waiting.add(r.getDevice());
                next();
            }

            @Override public void onScanFailed(int error) {
                Log.w(TAG, "looking for Macs over Bluetooth: " + error);
            }
        };

        private void next() {
            if (asking != null || waiting.isEmpty()) return;
            asking = waiting.remove().connectGatt(context, false, new BluetoothGattCallback() {
                @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
                    if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
                    else main.post(() -> asked(g, null));
                }

                @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
                    BluetoothGattService s = g.getService(MACS);
                    BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(ABOUT);
                    if (c == null || !g.readCharacteristic(c)) main.post(() -> asked(g, null));
                }

                @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) {
                    About a = status == BluetoothGatt.GATT_SUCCESS ? About.of(value) : null;
                    main.post(() -> asked(g, a));
                }
            }, BluetoothDevice.TRANSPORT_LE);
            main.postDelayed(tooLong, 8000);
        }

        private void asked(BluetoothGatt g, About about) {
            if (g == null || g != asking) return;
            main.removeCallbacks(tooLong);
            BluetoothDevice d = g.getDevice();
            g.disconnect();
            g.close();
            asking = null;
            if (about != null) found.mac(d, about);
            else if (tries.merge(d, 1, Integer::sum) < 3) waiting.add(d);
            next();
        }
    }
}
