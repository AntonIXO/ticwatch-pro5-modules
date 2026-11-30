#!/usr/bin/env python3
"""Assemble the pinned Vector/NeoZygisk + Assistant test bundle.

The framework ZIPs are official upstream release artifacts.  The Assistant
ZIP is the existing, locally verified Magisk payload; Vector does not rewrite
that APK on disk.  Its companion module applies settings hooks in-memory.
"""
from __future__ import annotations

import hashlib
import json
import stat
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / "build/vector-install"
MODULE = ROOT / "build/vector-watch-settings/VectorWatchSettings-debug.apk"
ASSISTANT = ROOT / "release/google-assistant-complete-2.2.0.zip"
VECTOR_ASSISTANT = ARTIFACTS / "google-assistant-vector-2.2.0.zip"
OUT = ROOT / "build/vector-assistant-bundle.zip"

VECTOR = ARTIFACTS / "Vector-v2.2-3080-Release.zip"
NEOZYGISK = ARTIFACTS / "NeoZygisk-v2.4-289-release.zip"
EXPECTED = {
    VECTOR.name: "9ee8323575d615f7b3f1076ff60b2a63a49390ef11881b52632311a37f6f79cc",
    NEOZYGISK.name: "93a1425c67bb89f58a0dcb9fc823ec93f6472214f221e667a70b67c6a6e061a1",
}


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require_zip(path: Path, module_id: str) -> None:
    with zipfile.ZipFile(path) as archive:
        prop = archive.read("module.prop").decode("utf-8")
    if not any(line.strip() == f"id={module_id}" for line in prop.splitlines()):
        raise RuntimeError(f"{path} is not module {module_id!r}")


def build_vector_assistant() -> None:
    """Remove the old bind-mounted DEX patch from a copy of the payload.

    The Vector module supplies those two boolean changes in-memory.  Keeping
    the original ZIP as the fallback preserves an easy rollback path.
    """
    with tempfile.TemporaryDirectory(prefix="vector-assistant-") as temp_name:
        stage = Path(temp_name)
        with zipfile.ZipFile(ASSISTANT) as source:
            source.extractall(stage)
        native_fix = stage / "native-fix/AssistantWearPrebuilt.patched.apk"
        if not native_fix.is_file():
            raise RuntimeError("source Assistant module has no native-fix payload")
        native_fix.unlink()
        native_fix.parent.rmdir()

        prop = stage / "module.prop"
        text = prop.read_text()
        text = text.replace("id=google-assistant-complete", "id=google-assistant-vector")
        text = text.replace("name=Google Assistant + offline SODA en-US (TicWatch Pro 5)",
                            "name=Google Assistant + Vector runtime patch")
        text = text.replace("version=2.2.0", "version=2.2.0-vector")
        text = text.replace("versionCode=22", "versionCode=2202")
        text = text.replace("description=Wear Assistant system split, ARMv7 speech libraries, framework overlay, and verified en-US SODA/MDD data for rooted TicWatch Pro 5.",
                            "description=AssistantWear payload with Vector in-memory compatibility hooks for rooted TicWatch Pro 5.")
        prop.write_text(text)

        # Require the framework and companion module before replacing the
        # working legacy payload; only disable the old overlay after its
        # installer has checked the full payload hash list.
        customize = stage / 'customize.sh'
        installer = customize.read_text()
        installer = installer.replace("ui_print '- Checking complete payload hashes'",
            '[ -f /data/adb/modules/zygisk_vector/module.prop ] || abort "Install Vector first."\n'
            '[ ! -f /data/adb/modules/zygisk_vector/disable ] || abort "Enable Vector first."\n'
            'pm path com.antonix.vectorwatchsettings >/dev/null 2>&1 || abort "Install VectorWatchSettings APK first."\n'
            "ui_print '- Checking complete payload hashes'")
        installer = installer.replace('for old in google-assistant-pixelwatch ',
                                      'for old in google-assistant-complete google-assistant-pixelwatch ')
        customize.write_text(installer)

        service = stage / "service.sh"
        service_text = service.read_text()
        service_text = service_text.replace('PATCH_APK="$MODDIR/native-fix/AssistantWearPrebuilt.patched.apk"\n', '')
        service_text = service_text.replace('TARGET_APK=/system/priv-app/AssistantWearPrebuilt/AssistantWearPrebuilt.apk\n', '')
        service_text = service_text.replace('The Classic GSA proxy\n# remains mounted for rollback/diagnostics, but is never selected by the\n# service script.',
                                            'The Classic GSA proxy remains available in the fallback module, but is\n# never selected by this Vector variant.')
        # Current Wear Assistant owns its voice selectors. Only the older
        # payloads need the legacy reconciliation loop.
        service_text = service_text.replace('settings put secure assistant "$NATIVE"\n', '', 1)
        service.write_text(service_text[:service_text.index("# PackageManager scans")] +
                           'pm enable --user 0 "$RECOGNITION" >/dev/null 2>&1 || true\n' +
                           'sh "$MODDIR/edoras-component-watchdog.sh" >/dev/null 2>&1 &\n')
        (stage / "edoras-component-watchdog.sh").write_bytes(
            (ROOT / "scripts/edoras-component-watchdog.sh").read_bytes())
        readme = stage / "README.txt"
        readme_text = readme.read_text()
        readme_text = readme_text.replace(
            "The signed Wear APK is scanned normally;\n"
            "after boot the service bind-mounts a DEX-checksummed compatibility copy and\n"
            "drops the stale ART cache. The bind mount is recreated on every boot. The\n",
            "The signed Wear APK is scanned normally. Vector applies the two\n"
            "version-locked AssistantWear compatibility hooks in memory. The\n")
        readme.write_text(readme_text +
                          "\nVector variant: the old native-fix payload is removed. Install the "
                          "VectorWatchSettings module and scope it to AssistantWear so the two "
                          "compatibility booleans are hooked in-memory.\n")

        payload_sha = stage / "payload.sha256"
        payload_sha.unlink()
        files = sorted(p for p in stage.rglob("*") if p.is_file() and p.name != "payload.sha256")
        payload_sha.write_text("".join(f"{sha256(p)}  {p.relative_to(stage)}\n" for p in files))

        VECTOR_ASSISTANT.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(VECTOR_ASSISTANT, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as out:
            for path in sorted(stage.rglob("*")):
                if path.is_dir():
                    continue
                info = zipfile.ZipInfo(path.relative_to(stage).as_posix(), (2026, 10, 14, 0, 0, 0))
                info.create_system = 3
                info.external_attr = (stat.S_IFREG | (0o755 if path.suffix == ".sh" else 0o644)) << 16
                info.compress_type = zipfile.ZIP_DEFLATED
                out.writestr(info, path.read_bytes(), compresslevel=6)


def main() -> None:
    build_vector_assistant()
    for path, module_id in ((VECTOR, "zygisk_vector"), (NEOZYGISK, "zygisksu"),
                            (VECTOR_ASSISTANT, "google-assistant-vector")):
        if not path.is_file():
            raise FileNotFoundError(path)
        require_zip(path, module_id)
    if not MODULE.is_file():
        raise FileNotFoundError(MODULE)
    for name, expected in EXPECTED.items():
        actual = sha256(ARTIFACTS / name)
        if actual != expected:
            raise RuntimeError(f"{name}: expected {expected}, got {actual}")

    manifest = {
        "vector": {"version": "v2.2 / 3080", "sha256": sha256(VECTOR),
                   "source": "https://github.com/JingMatrix/Vector/releases/tag/v2.2"},
        "neozygisk": {"version": "v2.4 / 289", "sha256": sha256(NEOZYGISK),
                      "source": "https://github.com/JingMatrix/NeoZygisk/releases/tag/v2.4"},
        "settings_module": {"file": MODULE.name, "sha256": sha256(MODULE)},
        "assistant_module": {"file": VECTOR_ASSISTANT.name, "sha256": sha256(VECTOR_ASSISTANT)},
        "assistant_fallback": {"file": ASSISTANT.name, "sha256": sha256(ASSISTANT)},
        "note": "Vector hooks Settings and AssistantWear in memory; the Vector Assistant module keeps the signed APK untouched.",
    }
    readme = """Vector + Assistant test bundle

1. On the tested TicWatch Pro 5 use NeoZygisk with Magisk built-in Zygisk off.
   Use exactly one provider. Install the framework ZIPs via the root manager.
2. Install Vector-v2.2-3080-Release.zip in the root manager and reboot.
3. Install modules/VectorWatchSettings-debug.apk, enable it in Vector Manager,
   and add it to the `system` scope.
4. Add the settings module to the `com.google.android.wearable.assistant`
   scope and install modules/google-assistant-vector-2.2.0.zip. Its installer
   disables google-assistant-complete, retaining it for rollback. Reboot.
5. Copy config/vector-watch-settings.properties to
   /data/system/vector-watch-settings.properties as root only when you want a
   settings override. An empty/missing file keeps the module inert.

NeoZygisk is the tested provider on this Magisk watch. Root and
Xposed hiding for NFC payment bypass is intentionally not part of this bundle.
"""
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as out:
        entries = {
            f"framework/{VECTOR.name}": VECTOR,
            f"framework/{NEOZYGISK.name}": NEOZYGISK,
            f"modules/{MODULE.name}": MODULE,
            f"modules/{VECTOR_ASSISTANT.name}": VECTOR_ASSISTANT,
        }
        for name, source in entries.items():
            info = zipfile.ZipInfo(name, (2026, 10, 14, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (stat.S_IFREG | 0o644) << 16
            out.writestr(info, source.read_bytes())
        extra = (("config/vector-watch-settings.properties",
                  (ROOT / "vector-watch-settings/config/vector-watch-settings.properties").read_bytes()),
                 ("manifest.json", (json.dumps(manifest, indent=2) + "\n").encode()),
                 ("INSTALL.md", readme.encode()))
        for name, content in extra:
            info = zipfile.ZipInfo(name, (2026, 10, 14, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (stat.S_IFREG | 0o644) << 16
            out.writestr(info, content)
    print(json.dumps({"bundle": str(OUT), "bytes": OUT.stat().st_size,
                      "sha256": sha256(OUT), "manifest": manifest}, indent=2))


if __name__ == "__main__":
    main()
