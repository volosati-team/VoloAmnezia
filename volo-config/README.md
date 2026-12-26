# VoloAmnezia remote config

`volo-config.json` is fetched by the Android app from the `volo-oneclick` branch.

## Fields

- `build` — latest app build number (`VoloRemote.APP_BUILD` in the app). When it is greater than the build installed on the device, the app can update itself.
- `update_flag` — master switch for automatic updates: `"green"` (or `true`) enables automatic config reload and app update; any other value (`"red"`, absent) disables them. Manual widget buttons still work.
- `config_version` — integer config revision. Bump it to reload configuration on connected devices; the app applies the new sites/apps and briefly reconnects the active VPN tunnel. `0` or absent disables config-version checks.
- `check_minutes` — how often the app checks this file while the flag is green (default 30, minimum 5). The app uses an inexact AlarmManager timer, so the system may delay a check in Doze.
- `apk_urls` — direct APK download mirrors for the update.
- `premium_key_enc`, `app_packages` — premium key (encrypted) and split-tunneling app list.

`volo-sites.json` is the split-tunneling sites list.

## How automatic update works

1. Every `check_minutes` the app reads `volo-config.json`.
2. When `update_flag` is green and `config_version` differs from the applied version, the app loads the new config and reconnects VPN only if it was connected (short drop while the tunnel restarts). If the app UI is not running, a notification asks to apply the config; otherwise it is applied on the next app open.
3. When `update_flag` is green and `build` is greater than the installed build, the app downloads the APK in the background without touching the tunnel. On Android 9 it starts the installer directly; on Android 10 a notification "update ready" opens the installer with one tap. After installation the app reconnects VPN automatically if it was connected.
