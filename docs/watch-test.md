# Guna overnight watch trial (#294)

The trial checks whether intervals between heartbeats (IBI) and wrist
temperature readings keep arriving while the watch screen is off. Each
sensor is tested separately. The watch keeps counts in memory and saves
only the latest summary and trial status. There is no phone link.

## Install on the watch

1. Once the workflow is on `main`, open GitHub Actions → **Watch release**
   → **Run workflow**, select `main` and run it. Download **guna-watch-release**
   from the successful run's Artifacts section and unzip it. Use the signed
   `guna-watch-release.apk`. Install only on a test watch. It shares the
   phone app's package name. Never uninstall the phone app for this test.
2. On the watch, open Settings → About watch → Software information.
   Tap Software version repeatedly until developer options appear.
   Enable ADB debugging and Wireless debugging in Developer options.
   Put the computer and watch on the same trusted Wi-Fi.
3. Use [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools).
   Open a terminal in the APK folder with adb on your path. Choose
   **Pair new device** under Wireless debugging. Replace the placeholders
   below with the watch address and ports. Enter the pairing code when
   prompted. The connection port is on the main Wireless debugging screen.

   ```text
   adb pair WATCH_IP:PAIR_PORT
   adb connect WATCH_IP:CONNECT_PORT
   adb -s WATCH_IP:CONNECT_PORT install -r guna-watch-release.apk
   adb disconnect WATCH_IP:CONNECT_PORT
   ```

4. Turn off wireless and ADB debugging. Separately, follow
   [Samsung's sensor developer mode instructions](https://developer.samsung.com/health/sensor/guide/developer-mode.html).
   Open Settings → Apps → Health Sensor Service (sometimes Health Platform).
   Tap the title about ten times. Read the terms and enable Developer mode
   if you agree. This mode is for testing only.

## Run one night

- First try five minutes with the watch on your wrist. Open **Guna trial**,
  tap **Start**, allow sensors and notifications, and wait for sensor status.
  Let the screen sleep. Open the app again and tap **Stop**. Scroll to see
  the result. An unavailable sensor does not prevent testing the other.
- For the overnight run, charge the watch beforehand, disable always-on
  display and start again before bed. Each Start replaces the last result.
  Leave the watch on and tap **Stop** in the morning. If you stop via the
  notification, reopen the app to read the result.
- Report only **hours**, **minutes without IBI**, **screen-off IBI %** and
  **screen-off skin temperature %**. Use “unavailable” where shown. Do not
  send logs, screenshots or raw readings. If interrupted, repeat the run.
  If the app warns of no valid intervals or missing samples, do not treat
  the run as a pass.
- Only complete minutes count. Screen-off percentages exclude minutes
  during which the display was interactive at any point. IBI coverage
  measures receipt, including intervals with a bad status.
- Disable Samsung sensor developer mode when testing ends. Remove **Guna
  trial** from the watch to clear its summary.

Real-watch result pending. See [ADR-018](adr/018-watch-overnight-sensors.md)
for the separate approval and transport checks before any phone transfer.
