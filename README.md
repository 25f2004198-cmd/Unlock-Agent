# Unlock Agent

Minimal native Android app (Kotlin, plain XML views). Every push to `main` is built by
GitHub Actions, and the debug APK is published to the
[`latest` release](../../releases/tag/latest). Nothing needs to be built locally.

## Install the APK on your phone

1. On your Android phone (Android 8.0 or newer), open this repo's
   **Releases → latest** page in the browser and tap **unlock-agent-debug.apk** to download it.
2. Open the downloaded file (from the notification or the Files / Downloads app).
3. If Android says installs from this source are blocked, tap **Settings**, turn on
   **Allow from this source** for your browser or Files app, then go back and tap **Install**.
4. If Play Protect warns about an unknown app, tap **More details → Install anyway**
   (it's a debug build, so it isn't Play-signed).
5. Open **Unlock Agent** and tap the three setup buttons in order:
   1. **Allow display over other apps**: turn the switch on for Unlock Agent, then press back.
      Without this, Android won't let the app open itself when you unlock.
   2. **Allow notifications**: a small "Unlock Agent is on" notification keeps it running.
   3. **Don't limit battery**: stops Android from killing it in the background.
6. Lock the phone and unlock it. The "Unlock Agent is alive" screen should pop up,
   showing how many times you've unlocked today. Tap **Continue** to carry on.

On Xiaomi, Oppo, Vivo, Realme or OnePlus phones, also turn on **Autostart** for Unlock Agent
(Settings → Apps → Unlock Agent), or the app may stop after a while or after a reboot.

To update, just download and install the newest APK the same way; it installs over the old
one. All builds are signed with the same debug key (`app/debug.keystore`, which is only a
throwaway debug key), so updates keep working.

> Note: if the repository is private, you need to be signed in to GitHub in the phone's
> browser to download the release.

## Project layout

- `app/src/main/java/com/unlockagent/MainActivity.kt` — setup screen (permissions)
- `app/src/main/java/com/unlockagent/UnlockService.kt` — always-on watcher that detects unlocks
- `app/src/main/java/com/unlockagent/UnlockActivity.kt` — screen shown on every unlock
- `app/src/main/java/com/unlockagent/BootReceiver.kt` — restarts the watcher after reboot or update
- `app/src/main/java/com/unlockagent/AppPrefs.kt` — on-device storage (unlock count)
- `app/src/main/assets/agent_system_prompt.md` — copy of the agent prompt, for later use
- `.github/workflows/build-apk.yml` — CI: builds every branch, publishes the release only from `main`
