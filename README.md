# VidGO

VidGO is an Android video editor for phones, aimed at the feature level of the leading mobile editors. It is a native
Kotlin rewrite of the desktop VideoTBD editor (C++20 / Qt 6 / MLT), and it reuses that editor's
algorithms where they suit a phone: captions and SRT, keyframes, the noise expander, the loudness meter,
the chroma key, the HDR tone-map and whisper.cpp transcription. All AI runs on the device. The app is
sideloaded, with no store, accounts or ads.

## Modules

| Module | What it is | Tests |
|---|---|---|
| `:core` | Pure Kotlin. The project model (times in µs), edit operations, undo, keyframes, speed curves, captions/SRT, transcript (text-based) editing, ducking, snapping, project JSON. | `gradlew :core:test` (JVM) |
| `:native` | NDK / C++20. whisper.cpp 1.9.5, RNNoise 0.2, the desktop denoiser and repair, the EBU R128 meter, a windowed-sinc resampler, voice effects and beat detection, behind JNI. | `gradlew :native:connectedDebugAndroidTest` |
| `:vision` | Background removal (segmentation masks), stabilization (camera path smoothing), auto-reframe and text-to-speech. | `gradlew :vision:connectedDebugAndroidTest` |
| `:engine` | A GLES 3 compositor shared by preview and export; MediaCodec decoding into OES textures; the audio mixer with the native DSP chain; the H.264/HEVC + AAC exporter; thumbnails and waveforms. | `gradlew :engine:connectedDebugAndroidTest` |
| `:ai` | Speech models (download and checks), transcription to captions, audio scan, beat sync, loudness normalization, speech detection. | `gradlew :ai:connectedDebugAndroidTest` |
| `:app` | The Jetpack Compose UI. | install and run |

The connected tests need a phone attached with USB debugging on.

## Rendering

`Compositor` renders a project at a time T into a framebuffer the size of the canvas, in these steps:

1. **Canvas fill:** black, a colour, or the main clip blurred.
2. **Main track:** one clip, or two inside a transition, mixed by a transition shader.
3. **Visual tracks above, in order.** Each clip goes through:
   - the layer pass: HDR→SDR, chroma key, adjustments, 3D LUT, shape mask, cutout mask;
   - its effect passes;
   - a blend onto the base (9 blend modes).

   Adjustment layers re-grade what is below them.
4. **Captions:** burned in.

The preview (`Player`) and the export (`Exporter`) both call the same `render`, so what you see is what you
get. Audio comes from the same `AudioMixer` in both. In the preview it drives `AudioTrack`, and that is the
master clock.

## Building

Install the NDK 28.2.13676358 and CMake 3.22.1 packages in the Android SDK, from Android Studio's SDK
Manager. Then:

```bash
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug      # onto the connected phone
./gradlew :core:test             # the model and edit tests
```

The native module builds whisper.cpp and RNNoise from their pinned release archives (fetched by CMake on
the first build). Native code is always built optimised, even in debug builds, because speech recognition
is far too slow without it.

## Licence

GPL-3.0, as the desktop VideoTBD it derives from. Third-party code and the licences it comes under:

| Component | Licence |
|---|---|
| whisper.cpp | MIT |
| RNNoise | BSD-3 |
| AndroidX / Media3 / MediaPipe / OpenCV | Apache-2.0 |
