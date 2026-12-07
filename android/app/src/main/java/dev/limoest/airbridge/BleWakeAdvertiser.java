package dev.limoest.airbridge;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.pm.PackageManager;
import java.security.SecureRandom;

/**
 * Broadcasts Apple's AirDrop v3 BLE Continuity wake-up advertisement (0x004C, type 0x05)
 * matching owly-airdrop/src/proto/ble.rs (BLE-1, BLE-2, BLE-3, BLE-5) so nearby macOS
 * and iOS devices wake up AWDL and start advertising _airdrop._tcp immediately.
 */
final class BleWakeAdvertiser {
    private static final int APPLE_COMPANY_ID = 0x004C;
    private final SecureRandom rng = new SecureRandom();
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback callback;
    private boolean active = false;

    synchronized boolean start(Context ctx) {
        stop();
        if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        try {
            BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return false;
            BluetoothLeAdvertiser adv = adapter.getBluetoothLeAdvertiser();
            if (adv == null) return false;

            byte[] tag = new byte[3];
            rng.nextBytes(tag);
            // [0x05, 0x12, 0x40, tag0, tag1, tag2, 0, 0, 0, 0, 0x03, 0..0 (9 bytes)]
            byte[] payload = new byte[20];
            payload[0] = 0x05;
            payload[1] = 0x12;
            payload[2] = 0x40;
            payload[3] = tag[0];
            payload[4] = tag[1];
            payload[5] = tag[2];
            payload[10] = 0x03;

            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(false)
                    .setTimeout(0)
                    .build();

            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(APPLE_COMPANY_ID, payload)
                    .build();

            AdvertiseCallback cb = new AdvertiseCallback() {
                @Override
                public void onStartSuccess(AdvertiseSettings settingsInEffect) {
                    active = true;
                }

                @Override
                public void onStartFailure(int errorCode) {
                    active = false;
                }
            };
            advertiser = adv;
            callback = cb;
            adv.startAdvertising(settings, data, cb);
            active = true;
            return true;
        } catch (Throwable ignored) {
            active = false;
            return false;
        }
    }

    synchronized boolean pulseRefresh(Context ctx) {
        return start(ctx);
    }

    synchronized void stop() {
        try {
            if (advertiser != null && callback != null) {
                advertiser.stopAdvertising(callback);
            }
        } catch (Throwable ignored) {
        }
        advertiser = null;
        callback = null;
        active = false;
    }

    boolean isActive() {
        return active;
    }
}
