#!/usr/bin/env bash
# Checks a signed release APK before it is published. CI runs it too, so a change that
# would stop a release is caught on the pull request.
# POST_NOTIFICATIONS is allowed for the one opt-in notification (ADR-017).
# Needs TAG (v<versionName>); PERSONAL_TERMS is optional. Usage: tools/check-release-apk.sh <apk>
set -euo pipefail
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
apk=$1
name=${TAG#v}
code=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts)

echo "== not debuggable"
if "$bt/aapt2" dump badging "$apk" | grep -q application-debuggable; then echo "FAIL: debuggable"; exit 1; fi

echo "== package, version"
badging=$("$bt/aapt2" dump badging "$apk")
head -1 <<<"$badging"
grep -q "name='app.guna.tracker'" <<<"$badging" || { echo "FAIL: package name"; exit 1; }
grep -q "versionName='$name'" <<<"$badging" || { echo "FAIL: versionName"; exit 1; }
grep -q "versionCode='$code'" <<<"$badging" || { echo "FAIL: versionCode"; exit 1; }

echo "== permissions (full list)"
perms=$("$bt/aapt2" dump permissions "$apk")
echo "$perms"
for p in android.permission.INTERNET android.permission.ACCESS_NETWORK_STATE \
         android.permission.FOREGROUND_SERVICE \
         android.permission.SCHEDULE_EXACT_ALARM android.permission.USE_EXACT_ALARM; do
  if grep -q "$p'" <<<"$perms" || grep -q "$p\$" <<<"$perms"; then echo "FAIL: requests $p"; exit 1; fi
done

echo "== components in the merged manifest"
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$apk" | grep -E 'E: (activity|activity-alias|service|receiver|provider)' -A2 | grep -E 'E: |android:name' || true
# Libraries (WorkManager, Health Connect, Glance) bring their own services;
# the app must declare none of its own (ADR-004 section 5), and the
# FOREGROUND_SERVICE permission is already banned above.
own=$("$bt/aapt2" dump xmltree --file AndroidManifest.xml "$apk" | grep -A1 'E: service' | grep -o 'Raw: "[^"]*"' | grep -v 'Raw: "androidx\.' || true)
if [ -n "$own" ]; then echo "FAIL: the app declares its own service: $own"; exit 1; fi

echo "== this build contains the habit-tracking work"
mkdir -p x && unzip -q -o "$apk" -d x
for c in TodayScreen HabitsScreen GunaWidgetReceiver WeeklyReviewScreen PulseScreen PatternsScreen BackupWorker; do
  n=$(cat x/classes*.dex | grep -a -c "$c" || true)
  echo "$c: $n"; [ "$n" -gt 0 ] || { echo "FAIL: $c missing"; exit 1; }
done
find x -name '*.imy' -o -name '*.zip' | while read -r z; do unzip -l "$z" 2>/dev/null | grep -E 'guna_engine/(habits|logical_day|baselines|hypothesis|intake)\.py' || true; done | tee engine-files.txt
[ "$(wc -l < engine-files.txt)" -ge 4 ] || { echo "FAIL: new engine modules not bundled"; exit 1; }

echo "== personal details"
# The words to look for live in a secret (a regex such as a|b), not in the repository.
if [ -n "${PERSONAL_TERMS:-}" ]; then
  hits=$( (cat x/classes*.dex; find x -name '*.imy' -o -name '*.zip' | xargs -r -n1 unzip -p 2>/dev/null; find x -type f ! -name '*.dex' ! -name '*.imy' -exec cat {} +) | grep -a -o -i -E "$PERSONAL_TERMS" | wc -l )
  [ "$hits" -eq 0 ] || { echo "FAIL: found $hits personal terms"; exit 1; }
  echo "none found"
else
  echo "skipped: no PERSONAL_TERMS secret"
fi
