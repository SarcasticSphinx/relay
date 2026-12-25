package dev.relayapp;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Bluetooth LE side of the phone: advertises, accepts the Mac's connection, and moves packets. */
@SuppressLint("MissingPermission")
final class PhoneLink {
    static final String TAG = "Relay";
    private static final UUID SERVICE = UUID.fromString("7B1E0001-5C0A-4B7E-9D43-C11BB21D6E01");
    /** Empty, and last in the list. macOS takes the last service for a changed one when another comes after it, and would let go of the link. */
    private static final UUID LAST = UUID.fromString("7B1E0008-5C0A-4B7E-9D43-C11BB21D6E01");
    private static final UUID RX = UUID.fromString("7B1E0002-5C0A-4B7E-9D43-C11BB21D6E01");
    private static final UUID TX = UUID.fromString("7B1E0003-5C0A-4B7E-9D43-C11BB21D6E01");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    /** A message of this many bytes is worth a faster connection. */
    private static final int LARGE = 4000;

    interface Listener {
        void onMessage(byte[] message);
        void onDisconnected();

        /** It no longer looks for the Mac as often. */
        void onCalm();
        /** Everything handed over so far is nearly sent. */
        void onRoom();
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothManager manager;
    private final Frames frames = new Frames();
    private final ArrayDeque<byte[]> outgoing = new ArrayDeque<>();
    private final Map<String, Integer> mtus = new HashMap<>();
    private BluetoothGattServer server;
    /** What Macs nearby may read about this phone, or null while it does not want to be found. */
    private volatile byte[] about;
    private BluetoothGattCharacteristic tx;
    private BluetoothDevice mac;
    private boolean sending;
    /** The same connection seen as a client: Android tells only clients the packet size reliably, and lets only them set the pace. */
    private BluetoothGatt pace;
    private boolean fast;
    private final Runnable slowDown = this::slowDown;

    PhoneLink(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        manager = context.getSystemService(BluetoothManager.class);
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
    }

    boolean bluetoothOn() {
        return manager.getAdapter() != null && manager.getAdapter().isEnabled();
    }

    void start() {
        if (server != null || !permitted(context) || !bluetoothOn()) return;
        server = manager.openGattServer(context, callback);
        if (server == null) {
            main.postDelayed(this::start, 5000);
            return;
        }
        BluetoothGattService s = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        s.addCharacteristic(new BluetoothGattCharacteristic(RX, BluetoothGattCharacteristic.PROPERTY_WRITE
                | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE));
        tx = new BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0);
        tx.addDescriptor(new BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE));
        s.addCharacteristic(tx);
        server.addService(s);
    }

    void stop() {
        main.removeCallbacks(calmDown);
        looking = false;
        dropMac();
        if (server != null) {
            try {
                BluetoothLeAdvertiser a = manager.getAdapter().getBluetoothLeAdvertiser();
                if (a != null) a.stopAdvertising(advertising);
                server.close();
            } catch (RuntimeException e) {
                Log.w(TAG, "stop: " + e);
            }
        }
        server = null;
        mtus.clear();
    }

    void setAbout(byte[] about) {
        this.about = about;
    }

    /**
     * For this long, in ms, the phone calls often. A computer that saves power listens only a tenth of the time, and with the usual pace
     * the two missed each other for up to ten seconds.
     */
    private static final long LOOKING = 30_000;
    private boolean looking;
    private final Runnable calmDown = this::calmDown;

    private void calmDown() {
        looking = false;
        advertise();
        listener.onCalm();
    }

    /** Whether it is worth waiting a moment for the Mac. */
    boolean looking() {
        return looking && mac == null;
    }

    /** Calls often again. For when the Mac should be there soon, or the user is waiting for it. */
    void look() {
        if (server == null || mac != null || !bluetoothOn()) return;
        boolean already = looking;
        looking = true;
        main.removeCallbacks(calmDown);
        main.postDelayed(calmDown, LOOKING);
        if (!already) advertise(); // starting anew would give the phone another address on the way
    }

    private void advertise() {
        if (server == null || !bluetoothOn()) return;
        BluetoothLeAdvertiser a = manager.getAdapter().getBluetoothLeAdvertiser();
        if (a == null) return;
        a.stopAdvertising(advertising);
        a.startAdvertising(new AdvertiseSettings.Builder()
                        .setAdvertiseMode(looking ? AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY : AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                        .setConnectable(true).setTimeout(0).build(),
                new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build(), advertising);
    }

    private final AdvertiseCallback advertising = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) {
            Log.i(TAG, "advertising" + (looking ? " often" : ""));
        }

        @Override public void onStartFailure(int error) {
            Log.w(TAG, "advertising failed " + error);
            if (error != ADVERTISE_FAILED_ALREADY_STARTED) main.postDelayed(PhoneLink.this::advertise, 10000);
        }
    };

    void send(byte[] message) {
        if (mac == null) return;
        if (message.length > LARGE) hurry();
        int mtu = mtus.getOrDefault(mac.getAddress(), 23);
        outgoing.addAll(Frames.split(message, Math.min(mtu - 3, 500)));
        pump();
    }

    /** Exchanges data more often for a few seconds. Used for pictures only, because it costs battery. */
    void hurry() {
        setPace(true);
        main.removeCallbacks(slowDown);
        main.postDelayed(slowDown, 4000);
    }

    /** Not while a picture is still on its way. */
    private void slowDown() {
        if (outgoing.isEmpty()) setPace(false);
        else main.postDelayed(slowDown, 1000);
    }

    private void setPace(boolean quick) {
        if (pace == null || quick == fast) return;
        fast = quick;
        pace.requestConnectionPriority(quick ? BluetoothGatt.CONNECTION_PRIORITY_HIGH : BluetoothGatt.CONNECTION_PRIORITY_BALANCED);
    }

    private void openPace(BluetoothDevice d) {
        pace = d.connectGatt(context, false, new BluetoothGattCallback() {
            @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
                if (status == BluetoothGatt.GATT_SUCCESS) main.post(() -> mtus.put(d.getAddress(), mtu));
            }
        }, BluetoothDevice.TRANSPORT_LE);
    }

    private void closePace() {
        main.removeCallbacks(slowDown);
        if (pace != null) pace.close();
        pace = null;
        fast = false;
    }

    @SuppressWarnings("deprecation")
    private boolean handOver(byte[] part) {
        if (!Old.TWELVE) return server.notifyCharacteristicChanged(mac, tx, false, part) == BluetoothStatusCodes.SUCCESS;
        return tx.setValue(part) && server.notifyCharacteristicChanged(mac, tx, false);
    }

    private void pump() {
        if (sending || mac == null || server == null || outgoing.isEmpty()) return;
        if (handOver(outgoing.peek())) {
            outgoing.remove();
            sending = true;
        } else {
            main.postDelayed(this::pump, 30);
        }
    }

    private void dropMac() {
        if (mac == null) return;
        mac = null;
        closePace();
        sending = false;
        outgoing.clear();
        frames.reset();
        listener.onDisconnected();
    }

    /** Bluetooth calls these on its own threads; everything is moved to the main thread, in order. */
    private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int status, BluetoothGattService s) {
            main.post(() -> {
                // All of them are there before the Mac comes, and stay. Until Android 13, the Mac hears of any change as if everything had
                // changed, and hangs up. That happened whenever the phone was locked or Relay was opened.
                if (server != null && SERVICE.equals(s.getUuid()) && server.addService(Air.forMacsNearby())) return;
                if (server != null && !LAST.equals(s.getUuid())
                        && server.addService(new BluetoothGattService(LAST, BluetoothGattService.SERVICE_TYPE_PRIMARY))) return;
                look();
            });
        }

        @Override public void onConnectionStateChange(BluetoothDevice d, int status, int state) {
            // Also reports watches, earbuds and so on. Only a device that subscribes to TX is treated as the Mac.
            if (state != BluetoothProfile.STATE_DISCONNECTED) return;
            main.post(() -> {
                mtus.remove(d.getAddress());
                if (d.equals(mac)) {
                    dropMac();
                    looking = false; // the phone has to call anew in any case
                    look();
                }
            });
        }

        @Override public void onMtuChanged(BluetoothDevice d, int mtu) {
            main.post(() -> mtus.put(d.getAddress(), mtu));
        }

        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int id, int offset, BluetoothGattCharacteristic c) {
            byte[] a = Air.ABOUT.equals(c.getUuid()) ? about : null;
            boolean ok = a != null && offset <= a.length;
            main.post(() -> {
                if (server != null) server.sendResponse(d, id, ok ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE, offset,
                        ok ? Arrays.copyOfRange(a, offset, a.length) : null);
            });
        }

        @Override public void onDescriptorReadRequest(BluetoothDevice d, int id, int offset, BluetoothGattDescriptor x) {
            byte[] v = d.equals(mac) ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            main.post(() -> {
                if (server != null) server.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, v);
            });
        }

        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int id, BluetoothGattDescriptor x,
                boolean prepared, boolean respond, int offset, byte[] value) {
            main.post(() -> {
                if (server == null) return;
                boolean on = value.length > 0 && value[0] == 1;
                if (on) {
                    dropMac();
                    mac = d;
                    Log.i(TAG, "Mac connected");
                    server.setPreferredPhy(d, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
                    openPace(d);
                } else if (d.equals(mac)) {
                    dropMac();
                }
                if (respond) server.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, value);
            });
        }

        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int id, BluetoothGattCharacteristic c,
                boolean prepared, boolean respond, int offset, byte[] value) {
            main.post(() -> {
                if (server == null) return;
                boolean ok = d.equals(mac) && !prepared && offset == 0;
                if (respond) server.sendResponse(d, id, ok ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE, 0, null);
                // A full first packet with more to come is most likely a picture. Speeding up takes a moment, so start at once.
                if (ok && value.length > 400 && (value[0] & 2) == 0) hurry();
                byte[] message = ok ? frames.add(value) : null;
                if (message != null) listener.onMessage(message);
            });
        }

        @Override public void onNotificationSent(BluetoothDevice d, int status) {
            main.post(() -> {
                if (!d.equals(mac)) return;
                sending = false;
                if (outgoing.size() < 8) listener.onRoom();
                pump();
            });
        }

        @Override public void onPhyUpdate(BluetoothDevice d, int tx, int rx, int status) {
            Log.i(TAG, "Bluetooth speed: " + tx + "M, " + rx + "M");
        }
    };
}
