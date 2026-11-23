# Unlock Agent

Minimal native Android app (Kotlin, plain XML views). Every time you unlock the phone, an
agent chat opens, asks why you're picking up the phone, and decides `allow`, `not_now` or
`open`. Every push to `main` is built by GitHub Actions, and the debug APK is published to the
[`latest` release](../../releases/tag/latest). Nothing needs to be built locally.

**This is a test version: there is no hard lock yet.** You can always leave the chat with
Back or Home.

## Install the APK on your phone

1. On your Android phone (Android 8.0 or newer), open this repo's
   **Releases → latest** page in the browser and tap **unlock-agent-debug.apk** to download it.
2. Open the downloaded file (from the notification or the Files / Downloads app).
3. If Android says installs from this source are blocked, tap **Settings**, turn on
   **Allow from this source** for your browser or Files app, then go back and tap **Install**.
4. If Play Protect warns about an unknown app, tap **More details → Install anyway**
   (it's a debug build, so it isn't Play-signed).

To update, download and install the newest APK the same way; it installs over the old one
and keeps your settings. Each APK has a build number (the GitHub Actions run number): the
release notes say which build is on the release page, and the top of the app's **Settings**
screen shows which build is installed. All builds are signed with the same debug key
(`app/debug.keystore`, a throwaway debug-only key), and the build checks this every time.

> If the repository is private, you need to be signed in to GitHub in the phone's browser
> to download the release.

## Set up (once)

Open **Unlock Agent**. It opens on the chat, which asks for an API key the first time:
tap that message (or the icon at the top right) to open **Settings**.

1. **API key**: paste a **Gemini** key (from Google AI Studio) or a **Claude** key (from the
   Anthropic Console, starting `sk-ant-`) and tap **Save key**. The app picks the provider
   from the key, and shows which one it detected. The key is stored only in the app's private
   storage on the phone, never in this repo.
2. Tap the four permission buttons in order:
   1. **Allow display over other apps**: lets the chat open itself when you unlock.
   2. **Allow notifications**: a small "Unlock Agent is on" notification keeps it running.
   3. **Don't limit battery**: stops Android from killing it in the background.
   4. **Allow usage access**: find Unlock Agent in the list and turn it on. This gives the
      agent your screen time for today.

On Xiaomi, Oppo, Vivo, Realme or OnePlus phones, also turn on **Autostart** for Unlock Agent
(Settings → Apps → Unlock Agent), or the app may stop after a while or after a reboot.

## Testing the agent

- Lock and unlock the phone (or open the app): the chat opens and the agent speaks first.
  While it's thinking you see pulsing dots. Reply in the box at the bottom.
- A small grey label under each agent message shows the decision (`talk`, `allow`,
  `not now` or `open`), the category, the model that answered, and how long the reply took
  (including gathering the CONTEXT for the first message). On `allow` or `open` the chat closes; on `not now` it stays open.
- **Settings → Testing → Simulate timer ended** starts a new session as if a 10-minute
  `allow` had just run out.
- **Settings → About me** lists the facts the agent remembered, each with a **Delete** button.
- It never opens during a phone call.

**Fail-open:** after an unlock, with no API key, no internet, an API error, or a reply
without a decision tag, the chat shows "Agent unavailable — opening phone" with the reason,
and closes. A broken agent never blocks the phone. When you open the app yourself, it shows
the error and lets you try again instead of closing.

## How it works

- Each session sends a CONTEXT block (time, screen time, unlocks, recent sessions, today's
  target and dopamine budget, remembered facts, the agent's recent messages) as the first
  message, with `agent_system_prompt.md` as the system prompt. The whole session's messages
  are sent on every turn.
- **Gemini keys:** `gemini-flash-lite-latest` (about 1 second per reply in testing), falling
  back to `gemini-3.1-flash-lite` and then `gemini-3.5-flash` when a model is busy (503),
  rate-limited (429), retired (404) or too slow (10 s per lite model, 30 s in total).
  The full Flash models took 15-60 seconds on the free tier, so they're only the last resort.
  1024 max output tokens, because thinking (on models that think) counts toward that limit.
- **Claude keys** (`sk-ant-…`): `claude-haiku-5-5`, 300 max tokens, thinking turned off so the
  short replies always have room for the decision tag.
- The agent ends every message with a tag like
  `[[decision=allow category=study mood=fine target="SQL joins"]]`. The app hides it, saves
  `target`, `budget` and `remember` facts for the next CONTEXT, adds 10 minutes to today's
  dopamine use for `dopamine=yes`, and logs each session (time, trigger, category, mood,
  decision) in a local SQLite database. Daily values reset at midnight.

## Project layout

- `app/src/main/java/com/unlockagent/ChatActivity.kt` — the agent chat (opened on unlock and from the icon)
- `app/src/main/java/com/unlockagent/SettingsActivity.kt` — API key and permissions
- `app/src/main/java/com/unlockagent/AboutMeActivity.kt` — remembered facts with delete buttons
- `app/src/main/java/com/unlockagent/Agent.kt` — picks Gemini or Claude from the saved key
- `app/src/main/java/com/unlockagent/GeminiClient.kt` — Gemini API call with model and time-limit fallback (HttpURLConnection + org.json)
- `app/src/main/java/com/unlockagent/ClaudeClient.kt` — Claude Messages API call (HttpURLConnection + org.json)
- `app/src/main/java/com/unlockagent/ContextBuilder.kt` — builds the CONTEXT block
- `app/src/main/java/com/unlockagent/TagParser.kt` — reads and hides the `[[...]]` decision tag
- `app/src/main/java/com/unlockagent/Db.kt` — SQLite: session log, agent messages, facts
- `app/src/main/java/com/unlockagent/AppPrefs.kt` — private settings and daily counters
- `app/src/main/java/com/unlockagent/ScreenTime.kt` — today's screen time from usage access
- `app/src/main/java/com/unlockagent/UnlockService.kt` — always-on watcher that detects unlocks
- `app/src/main/java/com/unlockagent/BootReceiver.kt` — restarts the watcher after reboot or update
- `app/src/main/assets/agent_system_prompt.md` — the agent's system prompt
- `.github/workflows/build-apk.yml` — CI: builds every branch, checks the signing key, publishes the release only from `main`
