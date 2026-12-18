# Changelog

All notable changes to this project are documented here. Format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

## [1.3.0] - 2026-12-10

### Added

- Next-word prediction: between words the suggestion strip offers likely
  next words. A shipped table (`assets/next_words.txt`, 20k context words,
  ~1 MB) built by `ml/tools/build_next_words.py` from C4 (ODC-BY 1.0) makes it
  work out of the box. Pairs the user types, swipes or picks are learned
  on-device on top of it (`NextWordPredictor`, `next_words_user.txt`) and
  outrank the table, gated like dictionary learning (no passwords, terminals
  or incognito fields) and excluded from backups. A swiped word taken back
  with backspace or replaced from the strip unlearns its pair.
- Emoji search: Enter inserts the top result, which is highlighted. Before
  typing, the search panel offers popular searches and recent emojis.

### Changed

- Typing logic (shift/caps lock, double-space period, auto-caps, swipe
  alternatives, emoji search keys) moved out of the `KeyboardScreen`
  composable into `TypingState`, a plain state holder with unit tests.
- The service is now the single owner of the word being typed (`currentWord`)
  and re-reads it from the editor on field start, external caret moves and
  backspacing across a word boundary (`WordContext`). The UI no longer keeps
  its own copy, so completions and learning can no longer disagree.
- Dictionary-learning gate reuses `FieldInputKind.allowsLearning` instead of
  repeating the password checks.
- Emoji picker redesign: evenly spaced monochrome category tabs, a heading
  per category, press feedback on emojis, an empty-state hint for Recent,
  and a bottom bar styled like keyboard keys. The search field has a
  caret, a clear button and a back arrow, and results scroll sideways.
- Emoji search ranking: every query word must match the start of a word in
  the emoji's name ("face" finds 😀, "hea red" finds ❤️). Aliases and exact
  names rank first. Substring matches need 3+ characters.
- Swipe: the neural encoder runs as Kotlin compiled from the exported model by
  castfile (`GeneratedSwipeEncoder`, weights in `swipe_encoder.castfile.bin`)
  instead of the hand-written interpreter. Its output matches `SwipeNet.kt`
  to within 1e-5, and a gesture decodes about 20% faster on a Galaxy M21.

### Fixed

- Possible native crash: freeing the Whisper model while a transcription was
  still running. Model use, load and release are now serialized
  (`GuardedModel`), and concurrent first uses no longer load it twice.
- Clipboard history could be overwritten with a single clip if a copy landed
  before the saved history finished loading.
- Typing could stall on the main thread behind a gesture decode or a full
  trie rebuild: `bumpScore` no longer shares the decode lock, and rebuilds
  build outside it and replay bumps made mid-build.
- Whole-word backspace after a swipe, and swapping a swiped word from the
  strip, now check that the word is still before the caret, so editors that
  never report selection changes cannot lose unrelated text.
- `SwipeNet.forward` no longer builds weight-name strings per gesture.
- Typing: a slow press on a key without alternates (Space, Enter, most
  letters) types it instead of nothing; holding a top-row letter types its
  digit when the number row is hidden, and keys with accents or symbols open
  the picker instead of typing one by themselves; shift comes back on when the keyboard reopens at a
  sentence start, and all-caps fields stay all caps; picking a suggestion
  inside a word replaces the whole word; punctuation after a picked word drops
  its automatic space; double-space period is one edit and only in prose
  fields; a tap no longer overtakes a swipe that is still decoding, and two
  quick swipes both land; a short drift types its letter instead of a word;
  the space-bar trackpad re-reads the word where the caret lands; dictation
  joins the sentence with a space and the right case.
- Swipe: common words that share a path with a contraction ("were"/"we're",
  "its"/"it's", "email"/"e-mail") are all reachable; 3,443 tokenizer-debris
  entries ("'re", "just-") are gone from the lexicon; slurs are not offered
  unless the user typed them; a word the user taught can be forgotten by
  long-pressing it in the strip, with an Undo for a few seconds (a long press
  on any other suggestion picks it); "I'm" and names typed mid-sentence with a
  capital keep it, while sentence starts and all-caps words do not.
- Privacy: a deleted clip stays deleted (on Android 7.x it can come back
  once after the keyboard process restarts), the clip on the clipboard expires
  an hour after it was copied, nothing is recorded while another keyboard is
  selected, clips are capped at 50,000 characters, and key previews and emoji
  recents are off in password and PIN fields.
- Voice: unsupported devices (x86_64 with ARM translation) get a message
  instead of a crash; a failed download no longer leaves 77 MB behind; the
  model is freed when idle or low on memory; silence and "[BLANK_AUDIO]" are
  not typed; errors are translated; audio focus is taken while recording.
- Accessibility: every preset passes WCAG contrast (a test guards it), markers
  use a contrast-safe indicator colour, the custom theme editor warns about
  unreadable colours, and keys, quick-settings switches, sliders, emoji tabs
  and colour swatches are labelled for TalkBack.
- Emoji: categories, popular searches and search work in Spanish; the Recent
  tab no longer reorders under the finger; emoji newer than the device's font
  are hidden.
- Companion app: tabs keep their state, Back returns to Home first, the mic
  deep link no longer replays on rotation, and a dark cold start doesn't flash
  white. Clipboard search in the keyboard can be typed into.
- Robustness: one bad clipboard entry no longer wipes the history, atomic
  writes are fsync'd and safe across concurrent writers, the input view's old
  composition is disposed on configuration changes, and the OTP clipboard read
  is off the main thread.
- Clipboard: one-time codes stay out of history (a clip that is only a code,
  or a code tied to a phrase like "your verification code is" or "is your
  OTP"), while ordinary clips with numbers or the word "code" ("Zip code
  94110", ticket numbers) are kept. Panel timestamps follow the locale and
  the 12/24-hour setting, clearing unpinned clips asks first, and pinning
  past the limit says why it was refused.
- Typing: punctuation typed in front of an existing word keeps one space
  before it, and a Space tapped next does not double it; a number, mention
  or emoji after the caret is spaced like a word; elisions ("o' clock") and
  closing quotes are spaced correctly; a long-pressed ß under Shift types ß;
  picking a word in an e-mail or URL field adds no trailing space.
- Learning: a capital after an opening quote, or a word with edge quotes or
  apostrophes, no longer changes how a word is shown; a word re-read from the
  text and then corrected or retyped is learned; e-mail, URL and
  no-suggestion fields teach nothing, and a next-word pair is learned only
  once seen twice and never from a swipe inside a word.
- Voice: dismissing the microphone dialog once no longer sends you to app
  settings (only when Android stops showing it), and that memory is not
  backed up; every dictation writes its own audio file, and a download cut
  off by a killed process is cleaned up.
- Readability and touch: hints, timestamps and empty-state text in the
  keyboard panels meet 4.5:1 contrast on every theme, including custom ones,
  and panel buttons are at least 48 dp.
- More slurs and profane compounds are kept out of suggestions.
- Swipe: touch samples that share a millisecond resample exactly as in
  training, and the space-bar trackpad starts after 13 dp on every screen.
- The unused `VIBRATE` permission is gone, and a release build without a
  signing key fails instead of producing an unsigned APK.

### Migrating from 1.2.0

- The application ID changed from `com.example.composekeyboard` to
  `io.github.xxparthparekhxx.composekeyboard`. The new build installs as a
  separate app: learned words, pinned clips and custom themes do not carry
  over. Enable the new keyboard in Android's input-method settings, then
  uninstall the old one.

## [1.2.1] - 2026-10-01

### Added

- Gboard-style OTP paste chip on API 30+: `method.xml` advertises
  `supportsInlineSuggestions`, and the service answers
  `onCreateInlineSuggestionsRequest` / `onInlineSuggestionsResponse` with an
  `InlinePresentationSpec` built from the chip's dp bounds. The chip inflates
  inside the spec's size range, with a defensive catch so a size mismatch
  drops the chip instead of crash-looping the IME.
- Playground "OTP" field type (numeric input with a `oneTimeCode` autofill
  hint) to exercise OTP detection and the inline chip.
- Comprehensive unit tests covering IME Enter/action handling, swipe-commit editing flow,
  selection echo tracking, and backup rule exclusions.

### Fixed

- Sized inline OTP chip spec from shared dp bounds and removed style passthrough.
- Neural encoder parity test: `swipe_reference.bin` fixture + `SwipeNetParityTest`
  guards the Kotlin forward pass against torch.
- `bumpScore` is now wired into every `SwipeDictionary.learn` call site.
- Single universal APK (ABI splits removed; duplicate `versionCode` rejected by Play).
- Whisper model download pinned to an immutable commit with SHA-256
  verification, metered-network warning, and cancel support.
- `updateBeam` synchronized against concurrent trie rebuilds.
- IME opts out of fullscreen extract mode.
- ProGuard rules document whisper-jni Maven group vs Java package name.
- Added MIT `LICENSE` and security/contribution docs.

## [1.2.0] - 2026-09-18

- Neural swipe decoder with layout-agnostic spectral head.
- Voice input via on-device Whisper Tiny.
- Companion app, theming, clipboard history, emoji picker.

[Unreleased]: https://github.com/xxparthparekhxx/keyboard/compare/v1.3.0...HEAD
[1.3.0]: https://github.com/xxparthparekhxx/keyboard/compare/62bcbf0...v1.3.0
[1.2.1]: https://github.com/xxparthparekhxx/keyboard/compare/v1.2.0...62bcbf0
[1.2.0]: https://github.com/xxparthparekhxx/keyboard/releases/tag/v1.2.0
