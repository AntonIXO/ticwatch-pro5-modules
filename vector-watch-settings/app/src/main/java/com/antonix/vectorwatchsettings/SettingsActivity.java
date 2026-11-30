package com.antonix.vectorwatchsettings;

import android.app.Activity;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Small root-backed configuration screen; no privileged API is required. */
public final class SettingsActivity extends Activity {
    private EditText googleComponent, googleVoice, geminiComponent, geminiVoice;
    private RadioGroup provider;
    private Switch aod, wifi;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Map<String, String> c = WatchSettingsModule.readConfig();
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(24, 18, 24, 18);
        TextView title = new TextView(this); title.setText("Vector Assistant"); title.setTextSize(22); box.addView(title);
        TextView hint = new TextView(this); hint.setText("Root is required. Changes are applied to the next settings read; restart Assistant if it is already running."); box.addView(hint);
        provider = new RadioGroup(this); provider.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton google = new RadioButton(this); google.setText("Google Assistant"); google.setId(View.generateViewId());
        RadioButton gemini = new RadioButton(this); gemini.setText("Gemini"); gemini.setId(View.generateViewId());
        provider.addView(google); provider.addView(gemini); provider.check("gemini".equalsIgnoreCase(c.get("assistant.provider")) ? gemini.getId() : google.getId()); box.addView(provider);
        googleComponent = field(box, "Google activity/component", value(c, "assistant.google_component", "com.google.android.wearable.assistant/.MainActivity"));
        googleVoice = field(box, "Google voice service", value(c, "assistant.google_voice_service", "com.google.android.wearable.assistant/com.google.android.libraries.search.assistant.invocation.android.voiceinteraction.service.assemblies.edoras.EdorasVoiceInteractionService"));
        geminiComponent = field(box, "Gemini activity/component", value(c, "assistant.gemini_component", "com.google.android.apps.bard/.shellapp.BardEntryPointActivity"));
        geminiVoice = field(box, "Gemini voice service", value(c, "assistant.gemini_voice_service", "com.google.android.wearable.assistant/com.google.android.libraries.search.assistant.invocation.android.voiceinteraction.service.assemblies.edoras.EdorasVoiceInteractionService"));
        aod = new Switch(this); aod.setText("Keep hotword active in Always on Display"); aod.setChecked("1".equals(c.get("assistant.keep_awake"))); box.addView(aod);
        wifi = new Switch(this); wifi.setText("Use phone network (disable watch Wi-Fi)"); wifi.setChecked("0".equals(c.get("global.wifi_on"))); box.addView(wifi);
        Button save = new Button(this); save.setText("Save"); box.addView(save); save.setOnClickListener(v -> save());
        Button restart = new Button(this); restart.setText("Restart Assistant"); box.addView(restart); restart.setOnClickListener(v -> root("am force-stop com.google.android.wearable.assistant"));
        setContentView(new ScrollView(this) {{ addView(box); }});
    }

    private EditText field(LinearLayout box, String label, String value) { TextView l = new TextView(this); l.setText(label); box.addView(l); EditText e = new EditText(this); e.setSingleLine(true); e.setText(value); box.addView(e); return e; }
    private static String value(Map<String,String> c, String key, String fallback) { String v = c.get(key); return v == null || v.isEmpty() ? fallback : v; }
    private void save() {
        StringBuilder s = new StringBuilder();
        boolean geminiSelected = provider.getCheckedRadioButtonId() == provider.getChildAt(1).getId();
        s.append("assistant.provider=").append(geminiSelected ? "gemini" : "google").append('\n');
        s.append("assistant.google_component=").append(googleComponent.getText()).append('\n');
        s.append("assistant.google_voice_service=").append(googleVoice.getText()).append('\n');
        s.append("assistant.gemini_component=").append(geminiComponent.getText()).append('\n');
        s.append("assistant.gemini_voice_service=").append(geminiVoice.getText()).append('\n');
        s.append("assistant.keep_awake=").append(aod.isChecked() ? "1" : "0").append('\n');
        s.append("assistant.native_direct_capture=").append(geminiSelected ? "1" : "0").append('\n');
        s.append("secure.doze_always_on=").append(aod.isChecked() ? "1" : "0").append('\n');
        s.append("global.stay_on_while_plugged_in=0\n");
        s.append("global.wifi_on=").append(wifi.isChecked() ? "0" : "1").append('\n');
        s.append("global.show_hidden_icon_apps_enabled=1\n");
        s.append("secure.tts_default_synth=com.google.android.tts\n");
        // AOD is user-controlled. Never lock the secure setting: a stale lock
        // would make the display policy impossible to restore after reboot.
        s.append("lock.global.wifi_on=true\nlock.global.show_hidden_icon_apps_enabled=true\nlock.secure.tts_default_synth=true\n");
        String encoded = Base64.encodeToString(s.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        root("echo " + encoded + " | base64 -d > /sdcard/vector-watch-settings.properties; chmod 660 /sdcard/vector-watch-settings.properties; "
                + "settings put secure assistant '" + shell(checkedComponent()) + "'; "
                + "settings put secure voice_interaction_service '" + shell(checkedVoice()) + "'; "
                + "settings put secure assistant_provider " + (geminiSelected ? "gemini" : "google") + "; "
                + "settings put secure assistant_google_component '" + shell(googleComponent.getText().toString()) + "'; "
                + "settings put secure assistant_google_voice_service '" + shell(googleVoice.getText().toString()) + "'; "
                + "settings put secure assistant_gemini_component '" + shell(geminiComponent.getText().toString()) + "'; "
                + "settings put secure assistant_gemini_voice_service '" + shell(geminiVoice.getText().toString()) + "'; "
                + "settings put secure assistant_gemini_voice_component '" + shell(geminiComponent.getText().toString()) + "'; "
                + "settings put secure tts_default_synth com.google.android.tts; "
                + "settings put secure doze_always_on " + (aod.isChecked() ? "1" : "0") + "; "
                + "settings put global wifi_on " + (wifi.isChecked() ? "0" : "1") + "; "
                + "settings put global show_hidden_icon_apps_enabled 1; "
                + "cmd appops set com.google.android.apps.bard RECORD_AUDIO " + (geminiSelected ? "allow" : "default") + "; "
                + "cmd appops set com.google.android.googlequicksearchbox RECORD_AUDIO " + (geminiSelected ? "allow" : "default"));
        root(wifi.isChecked() ? "svc wifi disable" : "svc wifi enable");
    }
    private String checkedComponent() { return provider.getCheckedRadioButtonId() == provider.getChildAt(1).getId() ? geminiComponent.getText().toString() : googleComponent.getText().toString(); }
    private String checkedVoice() { return provider.getCheckedRadioButtonId() == provider.getChildAt(1).getId() ? geminiVoice.getText().toString() : googleVoice.getText().toString(); }
    private static String shell(String value) { return value.replace("'", "'\\''"); }
    private static void root(String command) { try { Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command}); p.waitFor(); } catch (Throwable ignored) {} }
}
