# PureVoice Recorder

Production-ready Android app that captures audio **exclusively from an external USB microphone**, applies real-time **RNNoise** noise suppression, optionally isolates the **enrolled user's voice** using an ONNX speaker embedding model, and saves clean 16-bit mono WAV recordings.

## Features

- **USB mic detection & hot-plug handling** via `AudioManager` + `AudioDeviceCallback`
  - Detects `TYPE_USB_DEVICE` / `TYPE_USB_HEADSET`
  - Shows connected mic name
  - Stops recording/enrollment if the USB mic is disconnected mid-session
  - Recording is blocked unless a USB mic is connected (with an explicit "Allow built-in mic (testing)" toggle)
- **Low-latency C++ audio engine** using **Google Oboe**
  - Input, `LowLatency`, `Exclusive`, `Float`, `Mono`, `48000 Hz`
  - `InputPreset::Unprocessed` (bypasses Android AGC/filters where supported)
  - Binds to the selected USB device ID
  - No allocations / no mutex locks in the Oboe audio callback
- **Stage 1: RNNoise real-time denoise**
  - Exact 480-sample frames (10 ms @ 48 kHz)
  - Float `[-1, 1]` scaled to `[-32768, 32767]` before `rnnoise_process_frame()`, then scaled back
  - Live toggle in UI
- **Stage 2: Target speaker isolation (speaker lock)**
  - 7-second enrollment flow (USB mic)
  - Extracts a normalized speaker embedding via ONNX Runtime (`speaker_embedding.onnx` in `assets/`)
  - Saves voiceprint locally (`files/voiceprint/voiceprint_embedding.json`)
  - Every ~500 ms (with overlap) computes cosine similarity against enrolled embedding
  - Smooth gain attenuation (soft gate) with configurable threshold (default 0.65)
- **Lock-free SPSC ring buffer** passes processed audio from the real-time callback to a background writer thread
- **WAV writer** (16-bit PCM mono) updates RIFF/data sizes on stop
- **Jetpack Compose Material 3 UI**
  - USB status badge
  - Voice profile enrollment card
  - Real-time level meter, RNNoise toggle, Speaker Lock toggle, sensitivity slider
  - Record/Stop + timer
  - Recordings list with play/pause, share, delete

## Project layout

- `app/src/main/cpp/` — Oboe engine, RNNoise integration, ring buffer, WAV writer, JNI
- `app/src/main/java/com/purevoice/recorder/audio/` — USB tracker, JNI bridge, ViewModel
- `app/src/main/java/com/purevoice/recorder/data/` — recordings repository/model
- `app/src/main/java/com/purevoice/recorder/ui/` — Compose UI
- `app/src/main/assets/` — place `speaker_embedding.onnx` here

## Prerequisites

- Android Studio (Koala+ recommended) with:
  - Android SDK 35
  - NDK (r26+ recommended)
  - CMake 3.22.1
- A physical Android device with USB host support
- A USB microphone (USB-C adapter/OTG as needed)

> Note: USB audio input behavior varies by device/OEM. For best results use a device that supports USB audio class mics and test with the "Allow built-in mic" toggle only for development.

## 1) Get the code and add RNNoise sources

From the project root (`PureVoiceRecorder/`):

```bash
# Clone Xiph RNNoise C sources into the expected location
git clone --depth 1 https://github.com/xiph/rnnoise.git app/src/main/cpp/rnnoise
```

This project’s `CMakeLists.txt` compiles `app/src/main/cpp/rnnoise/src/*.c` automatically (excluding `rnnoise_demo.c`) and includes `app/src/main/cpp/rnnoise/include`.

## 2) Add the speaker embedding ONNX model (required for Speaker Lock)

Place a compatible speaker-embedding ONNX model at:

```text
app/src/main/assets/speaker_embedding.onnx
```

### Model expectations (important)
The app is model-agnostic but expects a common speaker-embedding layout:

- **Input:** mono waveform float32, shape `[1, N]` (also supports `[N]` or `[1, 1, N]`)
- **Output:** embedding vector float32, shape `[1, D]` or `[D]`
- **Sample rate:** the app resamples to 16 kHz internally before inference (typical for speaker models)

Recommended models (export to ONNX): ECAPA-TDNN / WeSpeaker / SpeechBrain speaker embedding models.  
If you use a model with different I/O (e.g. mel-spectrogram input), adapt `SpeakerVerifier.kt`.

RNNoise works without this file. Speaker Lock will remain disabled until a valid model is present and a voiceprint is enrolled.

## 3) Build

```bash
# From PureVoiceRecorder/
./gradlew :app:assembleDebug
```

APK output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## How to use

1. Connect a USB microphone to the phone (USB OTG/USB-C as required).
2. Launch **PureVoice Recorder** and grant microphone permission.
3. Confirm the top card shows **USB microphone connected** (green).
4. (Optional) Tap **Enroll voice (7s)** and read the prompt to enable Speaker Lock.
5. Toggle **AI Noise Cancellation (RNNoise)** and/or **Only My Voice (Speaker Lock)**.
6. Tap **Record** to capture; tap **Stop** to save a WAV file.
7. Use the list to play, share, or delete recordings.

## Notes / tuning

- **Similarity threshold** (default `0.65`): higher = stricter (more gating), lower = more permissive.
- **Speaker Lock** uses a soft gain gate (smooth attack/release) to avoid clicks.
- The verification window is 500 ms with overlap; similarity is computed on denoised audio.
- For production, keep the "Allow built-in mic (testing)" toggle off.

## License / third-party

- RNNoise: Xiph.Org (BSD-style license). See the cloned `rnnoise/COPYING` for details.
- Oboe: Google (Apache-2.0).
- ONNX Runtime: Microsoft (MIT).
