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
 * Quick Settings Tile #2: Toggle persistent OLED black mask (useful for KEEP_SCREEN_ON nav apps).
 */
public class PersistentMaskTileService extends TileService {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void requestTileUpdate(Context ctx) {
        try {
            requestListeningState(ctx, new ComponentName(ctx, PersistentMaskTileService.class));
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
        boolean showing = PocketGuardService.isMaskShowing();
        String nextAction = showing
                ? PocketGuardService.ACTION_HIDE_MASK
                : PocketGuardService.ACTION_SHOW_PERSISTENT_MASK;
        GuardPrefs.appendLogRes(this,
                showing ? R.string.log_tile_mask_hide : R.string.log_tile_mask_show);

        if (VolumeKeyAccessibilityService.collapseNotificationShade()) {
            mainHandler.postDelayed(
                    () -> PocketGuardService.startAction(this, nextAction),
                    130L
            );
        } else {
            Intent intent = new Intent(this, TileCollapseActivity.class);
            intent.putExtra(TileCollapseActivity.EXTRA_SERVICE_ACTION, nextAction);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                PendingIntent pi = PendingIntent.getActivity(
                        this, 32, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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
        boolean masking = PocketGuardService.currentMaskMode == BlackMaskOverlay.MODE_PERSISTENT;
        tile.setState(masking ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(getString(masking
                ? R.string.tile_mask_sub_active
                : R.string.tile_mask_sub_idle));
        tile.updateTile();
    }
}
