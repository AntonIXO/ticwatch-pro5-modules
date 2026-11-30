package com.antonix.mapsambientpatch;

import android.app.Activity;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.Toast;

public final class MapsAmbientSettingsActivity extends Activity {
    static final String ENABLED_KEY = "maps.ambient_bright_on_wrist";
    static final int DEFAULT_ENABLED = 1;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);

        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(this);
        content.setGravity(Gravity.CENTER);
        content.setPadding(padding, padding, padding, padding);
        Switch enabled = new Switch(this);
        enabled.setText("Wake screen on wrist raise in Maps");
        enabled.setChecked(isEnabled());
        enabled.setOnClickListener(view -> save(enabled));
        content.addView(enabled);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        setContentView(scroll);
    }

    private boolean isEnabled() {
        return Settings.Secure.getInt(getContentResolver(), ENABLED_KEY, DEFAULT_ENABLED) == 1;
    }

    private void save(Switch enabled) {
        boolean requested = enabled.isChecked();
        enabled.setEnabled(false);
        new Thread(() -> {
            try {
                String value = requested ? "1" : "0";
                Process process = new ProcessBuilder("su", "-c",
                        "settings put secure " + ENABLED_KEY + " " + value).start();
                process.waitFor();
            } catch (Exception error) {
                Log.w("MapsAmbientPatch", "Could not save wrist gesture setting", error);
            }
            runOnUiThread(() -> {
                boolean saved = isEnabled();
                enabled.setChecked(saved);
                enabled.setEnabled(true);
                if (saved != requested) {
                    Toast.makeText(this, "Could not save. Allow root access and try again.",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }, "MapsAmbientSettings").start();
    }
}
