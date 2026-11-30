# Vector Watch Settings

Follow the [Assistant installation steps](../README.md#google-assistant--gemini)
for the Magisk payload and the core Vector scopes.

The **Vector Assistant** launcher screen selects Google or Gemini, edits the
component names and controls AOD hotword capture and watch Wi-Fi. Saving uses
root to write secure settings. Restart Assistant after changing the provider.
The configured Assistant and voice service components must exist on the watch.

The source also contains hooks for the Google App
(`com.google.android.googlequicksearchbox`), the Bard shell
(`com.google.android.apps.bard`) and Google TTS (`com.google.android.tts`).
Add their respective Vector scopes if using those optional paths and the
matching apps are installed. For the phone-link route, the phone must already
be paired and have Gemini enabled.

To apply settings overrides, copy the sample
[`vector-watch-settings.properties`](config/vector-watch-settings.properties)
to `/data/system/vector-watch-settings.properties` as root. Rule keys use
`secure.NAME`, `global.NAME`, `system.NAME` or `assistant.NAME`.
`lock.<namespace>.NAME=true` prevents other components from changing that value.
