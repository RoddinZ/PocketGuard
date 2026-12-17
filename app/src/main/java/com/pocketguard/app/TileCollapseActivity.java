package com.pocketguard.app;

import android.app.Activity;
import android.os.Bundle;

/**
 * Fallback transparent activity used by Quick Settings Tiles only when AccessibilityService
 * is disabled, so TileService.startActivityAndCollapse() can dismiss the notification shade.
 */
public class TileCollapseActivity extends Activity {
    public static final String EXTRA_SERVICE_ACTION = "service_action";

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String action = getIntent().getStringExtra(EXTRA_SERVICE_ACTION);
        if (action != null && !action.isEmpty()) {
            PocketGuardService.startAction(this, action);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
