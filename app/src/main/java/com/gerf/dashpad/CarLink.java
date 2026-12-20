package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.gerf.dashpad.tesla.Framer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

/**
 * BLE link to the car, as in vehicle-command's pkg/connector/ble: find the beacon whose local
 * name is "S" + hex(SHA1(VIN)[0..8]) + "C", write framed messages to 0x212 (with response),
 * read indications from 0x213.
 */
@SuppressLint("MissingPermission")
final class CarLink {
    interface Listener {
        void onState(String state, boolean connected);

        void onMessage(byte[] message);

        /** The car's BLE address, once found by a scan (saved for direct connects). */
        default void onAddress(String address) {}
    }

    static final UUID SERVICE = UUID.fromString("00000211-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID TO_CAR = UUID.fromString("00000212-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID FROM_CAR = UUID.fromString("00000213-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final long SCAN_MS = 20_000;

    private final Context ctx;
    private final Listener l;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Framer framer = new Framer();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx;
    private int blockLength = 20;
    private boolean writing, ready, discovering;
    private String wantName;
    private BluetoothDevice device;
    private int attempts;
    private boolean direct; // connecting by saved address, no scan
    private static final long DIRECT_MS = 8_000;

    CarLink(Context ctx, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.l = l;
    }

    static String localName(String vin) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(vin.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder("S");
            for (int i = 0; i < 8; i++) s.append(String.format("%02x", d[i] & 0xFF));
            return s.append('C').toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    boolean ready() {
        return ready;
    }

    private boolean allowScan = true;

    void connect(String vin, String knownAddress, boolean allowScan) {
        this.allowScan = allowScan;
        h.post(() -> {
            BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a == null || !a.isEnabled()) {
                state("Bluetooth is off", false);
                return;
            }
            wantName = localName(vin);
            if (knownAddress != null && BluetoothAdapter.checkBluetoothAddress(knownAddress)) {
                // Straight to the car we found before: faster, and works from the background.
                direct = true;
                AppLog.add("ble", "connecting to saved address " + knownAddress);
                open(a.getRemoteDevice(knownAddress));
                h.postDelayed(directTimeout, DIRECT_MS);
                return;
            }
            if (!allowScan) {
                state("Car not in range", false);
                return;
            }
            startScan(a);
        });
    }

    private final Runnable directTimeout = () -> {
        if (direct && !ready) {
            AppLog.add("ble", "saved address didn't answer, scanning");
            fallBackToScan();
        }
    };

    private void fallBackToScan() {
        direct = false;
        h.removeCallbacks(directTimeout);
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (Exception ignored) {
            }
        }
        gatt = null;
        tx = null;
        attempts = 0;
        if (!allowScan) {
            state("Car not in range", false);
            return;
        }
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null || !a.isEnabled()) {
            state("Bluetooth is off", false);
            return;
        }
        startScan(a);
    }

    private void startScan(BluetoothAdapter a) {
        {
            scanner = a.getBluetoothLeScanner();
            if (scanner == null) {
                state("Bluetooth LE scanner unavailable", false);
                return;
            }
            state("Looking for the car (" + wantName + ")…", false);
            scanCb = new ScanCallback() {
                @Override
                public void onScanResult(int type, ScanResult r) {
                    ScanRecord rec = r.getScanRecord();
                    String name = rec == null ? null : rec.getDeviceName();
                    if (name == null) name = r.getDevice().getName();
                    if (wantName.equals(name)) {
                        stopScan();
                        AppLog.add("ble", "found car " + r.getDevice().getAddress() + " rssi " + r.getRssi()
                                + (r.isConnectable() ? "" : " (not connectable: too many BLE devices?)"));
                        l.onAddress(r.getDevice().getAddress());
                        open(r.getDevice());
                    }
                }

                @Override
                public void onScanFailed(int code) {
                    state("Scan failed (" + code + ")", false);
                }
            };
            ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            try {
                scanner.startScan(null, s, scanCb);
            } catch (SecurityException e) {
                scanCb = null;
                state("Allow Nearby devices and Location so DashPad can find the car", false);
                return;
            }
            h.postDelayed(scanTimeout, SCAN_MS);
        }
    }

    private final Runnable scanTimeout = () -> {
        if (scanCb != null) {
            stopScan();
            state("Car not found. Sit in or next to the car and check the VIN.", false);
        }
    };

    private void stopScan() {
        h.removeCallbacks(scanTimeout);
        if (scanner != null && scanCb != null) {
            try {
                scanner.stopScan(scanCb);
            } catch (Exception ignored) {
            }
        }
        scanCb = null;
    }

    private void open(BluetoothDevice d) {
        state("Connecting…", false);
        device = d;
        attempts++;
        try {
            gatt = d.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            state("Allow Nearby devices so DashPad can connect", false);
        }
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            h.post(() -> {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    AppLog.add("ble", "connected, asking for a bigger MTU");
                    discovering = false;
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                    if (!g.requestMtu(517)) {
                        discovering = true;
                        g.discoverServices();
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    AppLog.add("ble", "disconnected (status " + status + ")");
                    if (!ready && direct) {
                        fallBackToScan();
                        return;
                    }
                    if (!ready && attempts < 2 && device != null && gatt != null) {
                        // Android often fails the first LE connection (status 133): try once more.
                        try {
                            gatt.close();
                        } catch (Exception ignored) {
                        }
                        gatt = null;
                        BluetoothDevice d = device;
                        h.postDelayed(() -> open(d), 600);
                        return;
                    }
                    drop("Disconnected");
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            h.post(() -> {
                blockLength = Math.min(mtu, Framer.MAX_MESSAGE) - 3;
                if (discovering) return; // some phones report the MTU twice
                discovering = true;
                AppLog.add("ble", "MTU " + mtu + " (status " + status + "), writing " + blockLength + "-byte blocks");
                g.discoverServices();
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            h.post(() -> {
                if (ready || tx != null) return;
                BluetoothGattService s = g.getService(SERVICE);
                if (s == null) {
                    state("This doesn't look like the car's command service", false);
                    g.disconnect();
                    return;
                }
                tx = s.getCharacteristic(TO_CAR);
                BluetoothGattCharacteristic rx = s.getCharacteristic(FROM_CAR);
                if (tx == null || rx == null) {
                    state("Car's command characteristics missing", false);
                    g.disconnect();
                    return;
                }
                g.setCharacteristicNotification(rx, true);
                BluetoothGattDescriptor d = rx.getDescriptor(CCCD);
                if (d == null) {
                    markReady();
                    return;
                }
                byte[] v = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(d, v);
                } else {
                    d.setValue(v);
                    g.writeDescriptor(d);
                }
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            h.post(() -> {
                AppLog.add("ble", "indications on (status " + status + ")");
                markReady();
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            h.post(() -> {
                if (status != BluetoothGatt.GATT_SUCCESS) AppLog.add("ble", "write status " + status);
                writing = false;
                pump();
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            rx(value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT >= 33) return; // the 3-argument version handles it
            rx(c.getValue());
        }
    };

    private void rx(byte[] chunk) {
        if (chunk == null) return;
        List<byte[]> msgs = framer.add(chunk.clone(), System.currentTimeMillis());
        for (byte[] m : msgs) l.onMessage(m);
    }

    private void markReady() {
        if (ready) return;
        ready = true;
        direct = false;
        h.removeCallbacks(directTimeout);
        state("Connected to the car", true);
    }

    /** Queue one protocol message. */
    void write(byte[] message) {
        h.post(() -> {
            if (gatt == null || tx == null) {
                AppLog.add("ble", "not connected, message dropped");
                return;
            }
            queue.addAll(Framer.chunks(Framer.frame(message), blockLength));
            pump();
        });
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (writing || queue.isEmpty() || gatt == null || tx == null) return;
        byte[] chunk = queue.poll();
        boolean ok;
        if (Build.VERSION.SDK_INT >= 33) {
            ok = gatt.writeCharacteristic(tx, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                    == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        } else {
            tx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            tx.setValue(chunk);
            ok = gatt.writeCharacteristic(tx);
        }
        if (ok) {
            writing = true;
        } else {
            // The stack is busy; try again shortly.
            queue.addFirst(chunk);
            h.postDelayed(this::pump, 30);
        }
    }

    private void drop(String why) {
        boolean was = ready || gatt != null;
        ready = false;
        writing = false;
        queue.clear();
        tx = null;
        if (gatt != null) {
            try {
                gatt.close();
            } catch (Exception ignored) {
            }
        }
        gatt = null;
        if (was) state(why, false);
    }

    void close() {
        h.post(() -> {
            direct = false;
            h.removeCallbacks(directTimeout);
            stopScan();
            if (gatt != null) {
                try {
                    gatt.disconnect();
                } catch (Exception ignored) {
                }
            }
            drop("Disconnected");
        });
    }

    private void state(String s, boolean connected) {
        AppLog.add("ble", s);
        l.onState(s, connected);
    }
}
