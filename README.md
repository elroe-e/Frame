# Frame

Android color grading for Sony S-Log3 footage. This version is the color page: import, proxies, wheels, curves, LUTs, scopes and export.

Needs Android 14 or newer on a 64-bit ARM phone. Open the folder in Android Studio to build it.

## How a picture travels

1. FFmpeg decodes the camera file (10-bit 4:2:2 included) and `Renderer.load` turns it into S-Log3 code values in half-float.
2. `Shaders.GRADE` balances and exposes in linear light, grades in S-Log3 / S-Gamut3.Cine, then applies the Rec.709 look or a LUT.
3. The same shader feeds the screen, the scopes and the exporter, so an export matches the preview.

4:2:2 clips play from a 1080p 10-bit proxy that keeps the S-Log3 codes. Exports always read the original.

## Checks without a phone or an Android SDK

`tools/check` compiles the app's own code on a computer, runs the decoder and shaders on software OpenGL, and opens the screens in Robolectric.

    tools/check/resources.sh <aapt2> <android.jar> /tmp/apk
    tools/check/make-clips.sh
    cd tools/check && gradle test

`package.sh` there makes an installable APK from the same classes.

FFmpeg comes from the Bytedeco build (LGPL version 3), loaded as separate shared libraries.
