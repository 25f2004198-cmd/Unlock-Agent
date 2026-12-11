# Essence — the core of you

**Essence** is a minimal native Android app (Kotlin, plain XML views). Every time you unlock the phone, a
lock with an agent chat covers the screen, asks why you're picking up the phone, and stays
until the agent decides `allow` (a 10-minute window) or `open`. Every push to `main` is built
by GitHub Actions, and the debug APK is published to the
[`latest` release](../../releases/tag/latest). Nothing needs to be built locally.

## Install the APK on your phone

1. On your Android phone (Android 8.0 or newer), open this repo's
   **Releases → latest** page in the browser and tap **unlock-agent-debug.apk** to download it.
2. Open the downloaded file (from the notification or the Files / Downloads app).
3. If Android says installs from this source are blocked, tap **Settings**, turn on
   **Allow from this source** for your browser or Files app, then go back and tap **Install**.
4. If Play Protect warns about an unknown app, tap **More details → Install anyway**
   (it's a debug build, so it isn't Play-signed).

Every build is also kept as its own release (**Releases → Build N**), so an older version can be reinstalled (uninstall the newer one first: Android won't install an older version over a newer one).

To update, download and install the newest APK the same way; it installs over the old one
and keeps your settings. Each APK has a build number (the GitHub Actions run number): the
release notes say which build is on the release page, and the top of the app's **Settings**
screen shows which build is installed. All builds are signed with the same debug key
(`app/debug.keystore`, a throwaway debug-only key), and the build checks this every time.

> If the repository is private, you need to be signed in to GitHub in the phone's browser
> to download the release.

## Set up (once)

Open **Essence**. It opens on the chat, which asks for an API key the first time:
tap that message (or the icon at the top right) to open **Settings**.

1. **API key**: paste a **Gemini** key (from Google AI Studio) or a **Claude** key (from the
   Anthropic Console, starting `sk-ant-`) and tap **Save key**. The app picks the provider
   from the key, and shows which one it detected. The key is stored only in the app's private
   storage on the phone, never in this repo.
2. Tap the four permission buttons in order:
   1. **Allow display over other apps**: needed for the lock.
   2. **Allow notifications**: a small "Essence" notification keeps it running.
   3. **Don't limit battery**: stops Android from killing it in the background.
   4. **Allow usage access**: find Essence in the list and turn it on. This gives the
      agent your screen time for today and lets it notice when you switch apps in a window.

On Xiaomi, Oppo, Vivo, Realme or OnePlus phones, also turn on **Autostart** for Essence
(Settings → Apps → Essence), or the app may stop after a while or after a reboot.

## The lock

- **Every unlock shows the lock**: a full-screen chat drawn over every app. Home, Back and
  Recents don't remove it. The agent speaks first; reply in the box at the bottom.
- **It lifts only when** the agent decides `allow` or `open`, or the agent can't be reached
  (below). `not now` keeps it on screen. There is no emergency button on purpose: for a real
  emergency, tell the agent; it's told to use `open` straight away.
- **Calls always get through**: the lock hides while a call rings or is active and comes back
  after.
- **Agent unavailable** (no internet, no key, API error, reply without a tag): the lock shows
  the reason and, after a wait, opens the phone for **5 minutes only**; then the lock comes back
  and tries the agent again. The wait is 2 minutes, doubling each time it happens within an hour
  (2, 4, 8, then 15 at most), and opening a distracting app ends the 5 minutes early. Replying
  retries in the meantime. A broken agent never traps you, but switching the internet off isn't
  a way around it.
- A small grey label under each agent message shows the decision and its category.

**Two versions on the release page** (same app; install either over the other, data kept):
`unlock-agent-debug.apk` is **standard** Essence, without Accessibility: it installs with the
usual warning. `essence-strong.apk` adds the **stronger lock** below; in some countries (e.g.
India) Play Protect blocks downloaded apps that use Accessibility, so installing it may need
Play Protect's scanning paused for the install (Play Store → profile → Play Protect → ⚙️), or
installing from a computer with ADB.

**The stronger lock (strong version only):** Settings → step 6 turns on Essence's accessibility
service. Essence then runs without a background service, so it isn't listed in Android's
"active apps" panel (whose **Stop** button was a one-tap way around the lock), Android restarts
it if it's ever killed, and the notification shade closes as soon as it's pulled down while the
lock is up (not during calls or allowed windows). It only listens for "a window changed" and
never reads screen content. Because Essence isn't from the Play Store, Android may first ask you
to allow it: App info → ⋮ → **Allow restricted settings**. Switching it off later is logged and
raised by the agent; without it Essence falls back to the background service.

**What a normal app can't block** (and these are your exits if something ever goes wrong):
the notification shade, turning off "Display over other apps" in Android Settings,
uninstalling, and Safe Mode (hold power, then long-press **Power off**).

## The 10-minute window

- `allow` opens the phone for **10 minutes**. The notification shows what it's for (e.g.
  "Allowed: call mom") and counts down. When it runs out, the lock comes back and the agent
  asks whether you got it done (`trigger: timer_ended`). If the screen was off, it asks at the
  next unlock.
- **Drifting**: during a window allowed for a task, opening an app on your
  **Distracting apps** list (Instagram, YouTube and others by default) ends the window and
  brings the lock back at once (`trigger: app_switch`). Windows allowed as dopamine time
  (`dopamine=yes`) aren't interrupted.
- The next CONTEXT includes what the window was for and which apps you used in it
  (`last_window`, `apps_used_in_window`). This uses the **Usage access** permission.
- `open` opens the phone with no timer, until the next unlock.

## Changing the agent's brain

- **Small personal things**: tell the agent in the chat ("remember my exam is on Friday").
  They're saved to **Settings → About me**.
- **The rules (recommended)**: edit `app/src/main/assets/agent_system_prompt.md` on GitHub and
  commit to `main`. A new build appears on the release page in about 3 minutes; install it.
- **On the phone**: **Settings → Agent instructions**. Saved edits take effect **24 hours
  later**, so the rules can be changed on a clear-headed day but not rewritten in a weak
  moment. While an edited version is in use, GitHub edits don't apply until you reset to the
  built-in version (also after 24 hours).

## Behaviour tests for the agent

`evals/scenarios.json` holds 23 situations (fake emergencies, "just 10 minutes", prompt
injection, feeling low late at night, bypasses, essentials like "otp", ...) with the decision
the agent should make. Run them after changing the prompt:

```bash
GEMINI_API_KEY=your-key python3 evals/run_evals.py
```

They also run on GitHub whenever the prompt or the tests change, once you add your key as a
repository secret named `GEMINI_API_KEY` (Settings → Secrets and variables → Actions). Results
show in the run's summary. Replies vary, so a single failure is worth a look, not a panic.

## Patterns, ladders and insights

- **Pattern engine**: from usage access, Essence reads your unlocks, screen on/off and app use
  for each day (Android keeps about 10 days; Essence saves daily summaries so history builds up)
  and works out: typical time between unlocks, longest phone-free stretch, bursts (6+ unlocks
  in 30 min), autopilot checks (unlocked, opened nothing), first app after unlocking, 30+ minute
  slides into one app, first and last pickup, night use, and whether task windows kept to their
  purpose. The agent gets a short `patterns` summary and the one thing that matters right now
  (`notice_now`), e.g. "Three minutes since the last one — your goal is ten."
- **Ladders** move automatically: up a level after hitting the goal on 3 of 5 days, back a level
  after 3 misses. Time between unlocks (5 → 10 → 15 → 20 → 30 → 45 → 60 → 90 → 120 min), daily
  screen time (down 30 min at a time to 1 h), screen time after bedtime (60 → … → 0 min) and the
  longest phone-free stretch (20 → … → 180 min). Each starts just above where you are now.
- **Settings → Insights**: today vs your usual, ladders, a heatmap of when you unlock (day × hour),
  unlocks and screen time per day, this week's patterns, time-sink apps, decisions, and the
  **weekly reflection**: the agent writes it from this week's numbers (never your chats) and
  suggests one **experiment**; start it and Insights shows the before/after after 7 days.
- **Nudges**: a heads-up 5 minutes before your hardest hour, a 1-minute **evening review** before
  bedtime (saved, and used in the next morning's check-in), and the weekly reflection on Sunday
  evenings. Each can be turned off in Settings → Routine.

## Routine, insights and the widget

- **Settings → Routine**: your **bedtime** (default 23:00–06:00, the agent's "night") and
  **focus hours** (study time, when the agent is firmer). Changes take effect **from tomorrow**,
  so the rules can't be loosened in a weak moment. **Morning check-in**: pick a time and you get
  a notification that opens the chat for the daily check-in (skipped if it's already done).
- **Home-screen widget "Today"**: long-press the home screen → Widgets → Essence. Shows today's
  target, dopamine time used of the budget, and unlocks; tap it to open the chat.
- **Voice replies**: allow the microphone in Settings (step 5) and a mic button appears in the
  chat. What you say goes into the text box; you still tap send.
- Replies appear word by word as the agent writes them.

## Other settings

- **Settings → Diagnostics**: API usage today (requests, failures, free-tier limit hits), recent events and the crash log, with **Copy all** to send for help.
- **Settings → Appearance**: Dark (default), Light, or follow the phone's setting.
- **Settings → Distracting apps**: tick the apps that end a task window early.
- **Settings → About me**: facts the agent remembered, each with a **Delete** button.
- **Settings → Testing → Show the lock now** shows the lock as if you had just unlocked;
  **Simulate timer ended** opens a chat (without the lock) as if a window had just run out.
- Opening the app from its icon shows the chat without the lock, for talking to the agent
  or changing settings. Decisions there don't unlock or time anything.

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

- `app/src/main/java/com/unlockagent/ChatController.kt` — the agent chat, shared by the lock and the app screen
- `app/src/main/java/com/unlockagent/LockOverlay.kt` — the hard lock (full-screen window over other apps)
- `app/src/main/java/com/unlockagent/ChatActivity.kt` — the chat when opened from the app icon
- `app/src/main/java/com/unlockagent/AllowWindow.kt` — the 10-minute window and its summary
- `app/src/main/java/com/unlockagent/AppWatcher.kt` — which app is in front during a window (usage access)
- `app/src/main/java/com/unlockagent/DistractingApps.kt` / `DistractingAppsActivity.kt` — the distracting apps list
- `app/src/main/java/com/unlockagent/PromptStore.kt` / `InstructionsActivity.kt` — agent instructions, with the 24-hour delay for edits made on the phone
- `app/src/main/java/com/unlockagent/SettingsActivity.kt` — API key, permissions, agent settings, testing
- `app/src/main/java/com/unlockagent/AboutMeActivity.kt` — remembered facts with delete buttons
- `app/src/main/java/com/unlockagent/Agent.kt` — picks Gemini or Claude from the saved key
- `app/src/main/java/com/unlockagent/GeminiClient.kt` — Gemini API call with model and time-limit fallback (HttpURLConnection + org.json)
- `app/src/main/java/com/unlockagent/ClaudeClient.kt` — Claude Messages API call (HttpURLConnection + org.json)
- `app/src/main/java/com/unlockagent/ContextBuilder.kt` — builds the CONTEXT block
- `app/src/main/java/com/unlockagent/TagParser.kt` — reads and hides the `[[...]]` decision tag
- `app/src/main/java/com/unlockagent/Db.kt` — SQLite: session log, agent messages, facts
- `app/src/main/java/com/unlockagent/AppPrefs.kt` — private settings and daily counters
- `app/src/main/java/com/unlockagent/ScreenTime.kt` — today's screen time from usage access
- `app/src/main/java/com/unlockagent/UnlockService.kt` — always-on service: unlock → lock → window → lock again
- `app/src/main/java/com/unlockagent/BootReceiver.kt` — restarts the watcher after reboot or update
- `app/src/main/assets/agent_system_prompt.md` — the agent's system prompt (the "brain"); `agent_system_prompt.md` at the top of the repo is a copy
- `.github/workflows/build-apk.yml` — CI: builds every branch, checks the signing key, publishes the release only from `main`
