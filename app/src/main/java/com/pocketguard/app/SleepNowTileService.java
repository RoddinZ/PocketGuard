package com.pocketguard.app;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile #1: One-tap collapse shade and trigger 10s-transition sleep-without-lock.
 */
public class SleepNowTileService extends TileService {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void requestTileUpdate(Context ctx) {
        try {
            requestListeningState(ctx, new ComponentName(ctx, SleepNowTileService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onClick() {
        super.onClick();
        GuardPrefs.appendLogRes(this, R.string.log_tile_sleep);
        if (VolumeKeyAccessibilityService.collapseNotificationShade()) {
            mainHandler.postDelayed(
                    () -> PocketGuardService.startAction(this, PocketGuardService.ACTION_SLEEP_NOW),
                    130L
            );
        } else {
            Intent intent = new Intent(this, TileCollapseActivity.class);
            intent.putExtra(TileCollapseActivity.EXTRA_SERVICE_ACTION, PocketGuardService.ACTION_SLEEP_NOW);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                PendingIntent pi = PendingIntent.getActivity(
                        this, 31, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(intent);
            }
        }
        updateTile();
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean active = GuardPrefs.isKeepAliveEnabled(this);
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (PocketGuardService.isMaskShowing()) {
            tile.setSubtitle(getString(R.string.tile_sleep_sub_masked));
        } else {
            tile.setSubtitle(getString(active
                    ? R.string.tile_sleep_sub_active
                    : R.string.tile_sleep_sub_idle));
        }
        tile.updateTile();
    }
}
