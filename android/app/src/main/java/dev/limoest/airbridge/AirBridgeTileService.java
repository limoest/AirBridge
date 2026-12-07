package dev.limoest.airbridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class AirBridgeTileService extends TileService {
    public static void requestRefresh(Context ctx) {
        try {
            requestListeningState(ctx, new ComponentName(ctx, AirBridgeTileService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onStartListening() {
        syncTile();
    }

    @Override
    public void onClick() {
        if (AirBridgeService.isRunning()) {
            Intent stop = new Intent(this, AirBridgeService.class).setAction(AirBridgeService.ACTION_STOP);
            startService(stop);
        } else {
            SharedPreferences sp = getSharedPreferences("airbridge_prefs", MODE_PRIVATE);
            String driverId = sp.getString("driver_id", "");
            if (driverId.isEmpty()) {
                Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivityAndCollapse(open);
                return;
            }
            String devName = sp.getString("device_name", android.os.Build.MODEL);
            Intent start = new Intent(this, AirBridgeService.class)
                    .setAction(AirBridgeService.ACTION_START)
                    .putExtra(AirBridgeService.EXTRA_DRIVER_ID, driverId)
                    .putExtra(AirBridgeService.EXTRA_DEVICE_NAME, devName);
            startForegroundService(start);
        }
        syncTile();
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = AirBridgeService.isRunning();
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(on ? "可被发现" : "已关闭");
        tile.updateTile();
    }
}
