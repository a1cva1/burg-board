# Burg Board

A full-featured Android keyboard. App language: English. built from scratch. No fork, no copied keyboard code.

## Feature set (owner spec, 2026-12-12)
- Clipboard manager: history, tap to paste, clear
- Google Translate inside the keyboard (selected/clipboard text, EN <-> Bangla)
- Text editing panel: cursor arrows, select, copy / cut / paste / select all
- Themes: White by default; change in Settings (White/Dark/System/Ocean/
  Forest/Rose). System follows phone light/dark. No theme icon on the strip.
- Emoji/GIF section like Gboard, opened from the emoji key left of the
  spacebar, with Emoji | GIF tabs. GIF search is Tenor (same as Gboard);
  needs a free Tenor API key saved in the app. Tap a GIF to send it
  (commitContent).
- ONLY English bundled by default. Every other language is ONE downloadable
  layout pack from GitHub — Bangla জাতীয়, even Avro (basic phonetic engine
  included), and future languages the same way. Globe key switches between
  English and the active downloaded pack.

## Layout = Gboard, exactly (owner spec, 2026-12-12)
Not "similar" — key for key Gboard:
- English QWERTY rows, second row inset, Shift / letters / Backspace third row
- Bottom row: `?123 , [English spacebar dead centre] . enter` — equal width
  both sides so the spacebar sits in the middle (owner correction)
- ?123 page: `1-0` / `@ # $ _ & - + ( ) /` / `=< * " ' : ; ! ? ⌫`
- =< page: `~ \` | • √ π ÷ × § Δ` / `£ ¢ € ¥ ^ ° = { } \` / `?123 % © ® ™ ✓ [ ] ⌫`
- Bengali pack = Gboard's জাতীয় rows + Shift layer (downloadable, not bundled)
- ONE top bar like Gboard: menu toggle + language globe left, word
  suggestions in the SAME bar (no separate suggestion bar), voice-typing
  mic right. Feature options (clipboard/edit/emoji/GIF/translate/settings)
  stay hidden until the menu toggle opens them — not shown all the time.
  Transparent background, theme-colour line icons, NO emoji glyphs as icons,
  no sun/settings icon on the strip. Shift/enter/backspace drawn outlines.
- Voice typing: mic in the top bar, SpeechRecognizer (bn-BD / en-US),
  mic permission requested from the app screen.
- Number row: present, optional (Settings panel toggle, default ON;
  Bangla digits in Bangla mode)
- Word suggestions strip (EN + Bangla starter dictionaries, prefix match,
  tap to replace current word), optional toggle
- Gboard-ish geometry: ~50dp keys, 7dp corners, big letters

Gboard varies by phone/settings (number row, emoji key, theme, Bengali
transliteration vs জাতীয়), so the owner's own Gboard screenshot is the final
reference to match pixel-for-pixel.

## Remote layouts from GitHub (owner spec)
Layouts live in this repo under `layouts/` as JSON and the app downloads them
by request (raw GitHub URL set in the app), then caches them on-device.

Why: layout updates and bug-fix test layouts can be pushed to GitHub and
pulled by the app without shipping a new APK — the way devs usually send
updates/bug-test builds.

Rules for safety:
- Layout files are data only (rows of key labels). The app never downloads code.
- Schema is validated (row/key counts, label length) before use.
- HTTPS only. A bad or unreachable download keeps the last cached layout,
  and the bundled English layout is always the final fallback, so typing
  never breaks offline.

Schema:
```json
{ "id": "en-qwerty", "name": "English", "version": 1,
  "rows": [["q","w","e","r","t","y","u","i","o","p"],
           ["a","s","d","f","g","h","j","k","l"],
           ["z","x","c","v","b","n","m"]] }
```

## Notes / honest limits
- Translate uses the free `translate.googleapis.com` endpoint (same one
  Orbit Board used); the official Cloud Translation API needs a billed key.
- GIF search needs a provider key (Tenor/Giphy). No key, no GIFs — the panel
  is ready for it.
- Builds run on GitHub Actions only.

## Status
- v0.1 core: English QWERTY + symbols, Shift, hold-to-repeat backspace.
- v0.2 (this pass): toolbar + panels (clipboard, edit, theme, emoji, GIF
  placeholder, translate), remote-layout loader with cache + fallback,
  layout download screen in the app.
- Next: Bangla engine, GIF provider key, then first GitHub Actions build.
