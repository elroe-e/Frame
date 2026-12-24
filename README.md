# Frame

Android color grading and editing for log footage: 16 recording types from Sony, Samsung, Apple, Canon and others, a cutting timeline with sound, wheels, curves, hue curves, masks, LUTs, scopes, and 10-bit export from the original files.

Needs Android 14 or newer on a 64-bit ARM phone. Open the folder in Android Studio to build it.

## How a picture travels

1. FFmpeg decodes the camera file (10-bit 4:2:2 included) and `Renderer.load` turns it into S-Log3 code values in half-float.
2. `Shaders.GRADE` balances and exposes in linear light, grades in S-Log3 / S-Gamut3.Cine, then applies the Rec.709 look or a LUT.
3. `Log.kt` holds every recording type's published curve. The same shader feeds the screen, the scopes and the exporter, so an export matches the preview.

4:2:2 clips play from a 1080p 10-bit proxy that keeps the S-Log3 codes. Exports always read the original.

`Player` plays the timeline with two decoders taking turns, so cuts are gapless, and the sound is the clock. `Jobs.kt` makes proxies and exports in the background.

## Checks without a phone or an Android SDK

`tools/check` compiles the app's own code on a computer, runs the decoder and shaders on software OpenGL, and opens the screens in Robolectric.

    tools/check/resources.sh <aapt2> <android.jar> /tmp/apk
    tools/check/make-clips.sh
    cd tools/check && gradle test

`package.sh` there makes an installable APK from the same classes. The signing key is not in the repository; pass its path and set `FRAME_KEY_PASSWORD`.

FFmpeg comes from the Bytedeco build (LGPL version 3), loaded as separate shared libraries.
