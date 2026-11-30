#!/system/bin/sh

# Magisk service.d watchdog for the Wear VoiceInteractionService. Wear's role
# reconciliation can put Edoras back into disabledComponents after boot; only
# re-enable it when that state is observed so normal runs do not emit repeated
# PACKAGE_CHANGED broadcasts.

VOICE=com.google.android.wearable.assistant/com.google.android.libraries.search.assistant.invocation.android.voiceinteraction.service.assemblies.edoras.EdorasVoiceInteractionService
NATIVE=com.google.android.wearable.assistant/.MainActivity
PACKAGE=com.google.android.wearable.assistant

while true; do
  # 1.41 reconciles Edoras and both selectors itself. Re-enabling
  # the component against the app's decision kills an active query.
  case "$(pm list packages --user 0 --show-versioncode "$PACKAGE")" in
    "package:$PACKAGE versionCode:310694313"|"package:$PACKAGE versionCode:311432106") ;;
    *) exit 0 ;;
  esac
  if ! cmd package query-services --components --user 0 \
      -a android.service.voice.VoiceInteractionService -p "$PACKAGE" | grep -Fxq "$VOICE"; then
    pm enable --user 0 "$VOICE" >/dev/null 2>&1 || true
  fi
  [ "$(settings get secure assistant 2>/dev/null)" = "$NATIVE" ] || settings put secure assistant "$NATIVE"
  [ "$(settings get secure voice_interaction_service 2>/dev/null)" = "$VOICE" ] || settings put secure voice_interaction_service "$VOICE"
  sleep 10
done
