# Next update

Changes agreed for the next build. Items move out of this list when they ship.

## Agreed

1. **Window length = what I say, never more than 10 minutes.**
   - If I say how long I need ("I need to call someone, that'll take 3 minutes"), the window is
     exactly that long (`minutes=3`).
   - If I don't say, the agent picks a sensible length, at most 10 (10 by default).
   - Hard cap of **10 minutes** in the app (today it's 30), even if I ask for more:
     99% of things fit in 10 minutes.
   - If the work isn't finished, I ask again when the window ends (`timer_ended`), and the agent
     decides again.
   - To do: lower `AllowWindow.MAX_MINUTES` to 10; update the prompt's "Choose the window's
     length" bullet; add behaviour tests ("call someone, 3 minutes" → `minutes=3`;
     "give me 30 minutes for a form" → at most 10).

## Recommended, not yet agreed

- One-tap emergency calls from the lock (112 and 2–3 chosen contacts; dial only, no escape).
- Keep the last few builds as numbered releases, so a bad update can be rolled back.
- Rotate the Gemini API key (it was shared in a chat) and consider a paid key for privacy.
- Make the GitHub repository private (the prompt contains personal details).
