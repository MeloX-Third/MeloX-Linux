"""Check packaged read-only credits against the exact public Android source without a checkout or network."""
from pathlib import Path
import argparse, re, subprocess, xml.etree.ElementTree as XML
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("android_repo", type=Path)
a = parser.parse_args(); desktop = Path(__file__).resolve().parents[1]; revision = "763bf513e550fa17be2654fa044846dcd197986a"
def source(path):
    return subprocess.check_output(["git", "-C", a.android_repo, "show", f"{revision}:{path}"])
settings = source("android/app/src/main/kotlin/com/lladlam/melox/ui/settings/SettingsScreen.kt").decode()
pairs = re.findall(r"stringResource\(R.string.settings_about_sponsor_(\w+)\) to stringResource\(R.string.settings_about_sponsor_amount_(\w+)\)", settings)
source_kt = (desktop / "desktop/src/desktopMain/kotlin/melox/ui/screens/AboutSponsors.kt").read_text(encoding="utf-8")
roster = source_kt.split("internal fun aboutSponsorRows(", 1)[1].split(").map", 1)[0]
assert len(pairs) == 7 and re.findall(r'"(\w+)" to "(\w+)"', roster) == pairs, "credit row order or identity differs"
for suffix, xml in [("", "android/app/src/main/res/values/strings.xml"), ("-ja", "android/app/i18n/values-ja/strings.xml"), ("-zh-rCN", "android/app/i18n/values-zh-rCN/strings.xml"), ("-zh-rTW", "android/app/i18n/values-zh-rTW/strings.xml")]:
    strings = {entry.get("name"): "".join(entry.itertext()) for entry in XML.fromstring(source(xml)).findall("string") if entry.get("name", "").startswith(("settings_about_sponsor_", "settings_about_sponsors_"))}
    keys = {"settings_about_sponsors_title", "settings_about_sponsors_note"}
    for name, amount in pairs: keys.update((f"settings_about_sponsor_{name}", f"settings_about_sponsor_amount_{amount}"))
    assert keys == strings.keys()
    path = desktop / "desktop/src/main/resources/desktop-overlay/credits" / f"sponsors{suffix}.properties"
    rows = [line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    assert len(rows) == len(keys) and dict(rows) == strings, f"localized credits differ for {suffix or 'default'}"
print("PASS: four bundled locales, 16 keys each, seven read-only public Android credits in order")
