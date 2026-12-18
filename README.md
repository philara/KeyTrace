# KeyTrace

A private Android keyboard: neural swipe typing, clipboard history, themes,
and on-device voice dictation with NVIDIA Parakeet — built with Jetpack
Compose, and holding **no network permission at all**.

KeyTrace is a fork of [Compose Keyboard](https://github.com/xxparthparekhxx/keyboard)
by Parth Parekh, rebranded and extended. The neural swipe decoder — a
hand-written Kotlin TCN trained on ~900,000 real gestures, running fully
on-device with zero inference dependencies — is upstream's work and deserves
the credit.

## Why it is private

- **No INTERNET permission.** Android's kernel blocks every socket the app
  could ever open. KeyTrace cannot upload your keystrokes, your voice, or
  anything else — not by policy, by construction.
- **Voice typing runs fully on-device** via sherpa-onnx with ONNX Runtime
  1.28.2 — the release before Microsoft's telemetry SDK entered official
  builds. The shipped binary is verified to contain no telemetry provider,
  no Microsoft endpoints, and no telemetry storage.
- **The speech model is imported manually** — the app cannot download
  anything. You fetch the model files yourself and hand them to the app.
- Suggestions and word learning never leave the device, never run in
  password or incognito fields, and are excluded from backups.

Verify the claims yourself on any release APK:

    aapt dump badging keytrace-arm64-v8a-release.apk | grep permission

## Voice typing (Parakeet)

1. Download the four files (encoder.int8.onnx, decoder.int8.onnx,
   joiner.int8.onnx, tokens.txt) of one of the models below to your phone.
2. Open KeyTrace → Settings → Voice typing → **Choose model files**,
   select all four, done.

Any sherpa-onnx NeMo transducer model works — pick what fits your phone:

- [Parakeet TDT 0.6B v2 — English, int8 (~660 MB)](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/tree/main)
- [Parakeet TDT 0.6B v3 — 25 European languages, int8 (~660 MB)](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/tree/main)
- More variants (including smaller models): the
  [sherpa-onnx model catalog](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/offline-transducer/nemo-transducer-models.html)

## Features

- Neural glide/swipe typing with trie-constrained beam search, geometric
  fallback decoder, and on-device word learning
- On-device next-word prediction
- Clipboard history (up to 50 clips, searchable, pinnable)
- Emoji picker across the 9 Unicode groups
- 8 built-in themes + custom theme editor with HSV color picker
- Voice dictation (Parakeet, on-device, model imported by the user)
- Spacebar cursor drag, long-press accents, adjustable height and number row

## Build

Requires JDK 17 and the Android SDK (command-line tools are enough — no
Android Studio, no NDK; sherpa-onnx ships as a prebuilt AAR).

    ./gradlew assembleDebug
    ./gradlew assembleRelease

Release builds sign via keystore.properties (see keystore.properties.example);
add -PallowUnsignedRelease for a local unsigned build. Per-ABI split APKs are
produced automatically (arm64-v8a, armeabi-v7a, x86_64) with unique version
codes.

## License

MIT — see [LICENSE](LICENSE). KeyTrace is a derivative of
[Compose Keyboard](https://github.com/xxparthparekhxx/keyboard); the original
copyright notice is retained as the MIT license requires.
