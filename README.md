# Frame

Android color grading and editing for log footage: 17 recording types from Sony, Samsung, Apple, Canon and others, a multi-track timeline with sound, wheels, curves, hue curves, masks, LUTs, scopes, and 10-bit export from the original files.

Needs Android 14 or newer on a 64-bit ARM phone. Open the folder in Android Studio to build it.

## How a picture travels

1. FFmpeg decodes the camera file (10-bit 4:2:2 included) and `Renderer.load` turns it into the camera's code values.
2. `Renderer.grade` draws a `Recipe`, which `Timeline.recipe` puts together for one moment: the nodes of the clip, its group and the timeline, the working space and the output. The input transform brings any recording type to the working space (usually S-Log3 / S-Gamut3.Cine), each node draws the next picture, mixers bring branches together, and the last pass applies the Rec.709 output or a LUT. A pass runs again only when something before it changed, and pictures that nothing needs any more make room for the next. The pictures in between are 32-bit float, because half float drifted by more than one 10-bit code.
3. `Log.kt` holds every recording type's published curve. The same passes feed the screen, the scopes and the exporter, so an export matches the preview. `Hdr.kt` has the numbers behind HDR10 and HLG: the scene light in between is that of HLG, and ordinary video is laid in with its white at 203 nits. `gl/Meters.kt` counts pixels for the scopes on the graphics chip.

4:2:2 clips play from a 1080p 10-bit proxy that keeps the S-Log3 codes. Proxies are made on request, or automatically if switched on; without one, FFmpeg decodes the camera file on the processor and late frames are left out. Exports always read the original.

## The project

`color/Grade.kt` has the settings of a node and its masks, `color/More.kt` the tools that most nodes do without, `color/Graph.kt` has the nodes and every way to change a graph, and `color/Anim.kt` the keyframes, for nodes and for the motion of clips. `Document.kt` is the whole project: media, timelines, tracks, pieces and their grade nodes. It never changes in place. `History` keeps the documents before and after each edit, so undo is always exact, and `amend` applies news about files (a finished proxy) to every step. `Project.kt` saves after every change on its own thread, reads files from every earlier version, and goes back to a backup if the file is damaged.

The screens are laid out for a phone held in one hand. Nothing lies on the picture, what is used all the time stands in one row near the thumb (`step` in `MainActivity.kt`), and the rest is in `Tray.kt`, which slides up, or behind a heading that opens (`fold`). `PagesTest` draws every page at phone size.

`MediaPage.kt` shows the pool. `Card.kt` reads folders and copies cards with checksums, and `SoundSync.kt` lines up two recordings by how their loudness rises and falls, which is exact to about 1/100 second. The camera files stay where they are.

`Edits.kt` holds every edit command as a function from one timeline to the next, on whole frames. `TimelineView.kt` draws the tracks and turns touches into those commands. `Speed.kt` says which moment of a file a clip shows when it runs at other speeds, and `Pose.kt` where its picture goes. `ClipPanel.kt` has the controls for both, `Turned.kt` finds the frames for the exporter, and `TrimView.kt` shows the two frames at a cut. `Stack.kt` has the clips without a file: compound clips, adjustments and colors. It opens compound clips into one stack of pictures, and the preview, the player and the exporter all draw from that.

`Player` plays the timeline on up to six decoders: one for each picture in view, and the next ones waiting on their first frame, so cuts are gapless. The sound of all tracks is mixed and is the clock. `Compositor` stacks the graded pictures, for the screen and the exporter alike. `Jobs.kt` makes proxies and exports in the background.

`Passing.kt` holds transitions, which `gl/` draws, and `Title.kt` text and its movement, which `text/Lettering.kt` turns into pictures. `text/Subtitles.kt` reads and writes SRT and VTT.

`Order.kt` says what a finished file is to be like and keeps the queue. `Render.kt` makes it: `Drawing` draws the timeline frame by frame from the original files, and a maker for the phone's encoder, for FFmpeg or for single pictures takes them. `FfmpegOut.kt` writes ProRes, AV1, FLAC, AAC, PNG, TIFF and EXR.

`sound/` is the sound engine, without anything from Android in it: `Strip.kt` names every effect and its settings, `Dsp.kt` does the arithmetic, and `Desk.kt` puts tracks and submixes together. `Mixdown` in `media/Media.kt` feeds it with the clips, for the playback and the exporter alike. `SoundPanel.kt` is the mixer page, `Voice.kt` and `Recorder.kt` record a voice-over.

`color/Library.kt` has all effects as text, in the language that [EFFECTS.md](EFFECTS.md) explains. `color/Effect.kt` reads it, `gl/Fx.kt` makes shaders from it, and `Renderer` runs them as one more kind of node. `EffectsPanel.kt` has their controls. Every effect has a kept picture in `tools/check/src/test/resources/effects` that a check compares it with.

`comp/` makes composites. `Comp.kt` is the graph of tiles that is saved with a clip, `Composer.kt` draws it for one moment and keeps what did not change, and `Tiles.kt` has the shaders. Everything in it is S-Log3 in S-Gamut3.Cine as half floats, multiplied by its alpha. `Compositor` runs it before the grade, for the preview and the exporter alike. `CompPage.kt` and `BoardView.kt` are its page.

`ai/` holds the subject masks. `Tracker` finds a subject in one frame after another with the EdgeTAM model, and `Lite` runs its networks on the phone's AI chip. `Follower` keeps a close-up around the subject, so that the small masks of the model are sharp. `Mattes` follows a subject between the tapped frames, both ways, and keeps the masks in files named after the taps they came from, so undo finds the old ones again. `Subjects` is the one thread on which all of this runs. `Models.kt` downloads the model when it is first needed, and `MaskTest.kt` is a speed test for it. [MODELS.md](MODELS.md) lists the models and their licenses.

`motion/` holds tracking and stabilization. `Flow.kt` follows points from frame to frame (pyramidal Lucas-Kanade) and fits a movement to them that ignores points going their own way. `Motion` is a finished track, kept as a file that never changes; the project only holds its number, so undo finds old tracks again. `Steady.kt` evens out a camera's path and works out the smallest enlargement that hides the edges, and `Compositor` warps the graded picture with it as the last step. `Watch.kt` runs both over a clip in the background.

## Checks without a phone or an Android SDK

`tools/check` compiles the app's own code on a computer, runs the decoder and shaders on software OpenGL, and opens the screens in Robolectric.

    tools/check/resources.sh <aapt2> <android.jar> /tmp/apk
    tools/check/make-clips.sh
    cd tools/check && gradle test

`package.sh` there makes an installable APK from the same classes. The signing key is not in the repository; pass its path and set `FRAME_KEY_PASSWORD`.

FFmpeg comes from the Bytedeco build (LGPL version 3), loaded as separate shared libraries.
