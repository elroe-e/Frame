# Changelog

## 0.16.1
- All pages are rebuilt for a phone held in one hand. Nothing was taken out, but much less is on the screen at the same time.
- The picture has nothing lying on it. Compare, scopes and full screen stand in one line below it, and everything else about the view is behind the eye.
- Tools that are used all the time stand in one row near the thumb, with a word below each. The rest slides up when it is asked for, or opens under a heading.
- Edit: a chosen clip shows Motion, Speed, Sound, Effects, and the timeline has the room until one of them is tapped. Everything that can be put on the timeline is behind "Add".
- Color: five tabs instead of ten, the others are behind "More". On a phone there is one large wheel, and the other three are tapped to swap places with it. Scopes are off until they are switched on, and Frame remembers that.
- Media: bins, search and filters each open with one tap, and a chosen clip has its tools at the bottom.
- Composite, Audio, Deliver: settings open one group at a time.
- The Export button is gone from the top. Exporting is on the Deliver page, and the progress shows at the top while it runs.
- The Cut page button is hidden until that page has something on it.
- Playback that reaches the end always stops on the very last picture, also when the phone could not keep up.
- Projects are saved as before.

## 0.16
- A Composite page: pictures are put together inside of one clip from tiles with wires between them, before the result goes on to the Color page. Tiles are moved, wired, switched and arranged by finger, and any of them can be looked at by itself, with its alpha.
- Green and blue screens: a chroma key whose screen color is tapped in the picture, a clean plate that evens out a badly lit screen, inputs for what to leave out and what to keep, cleaning of the empty and the solid part, softening, and taking the screen's light off skin and hair. A luma key for bright or dark things.
- Masks: box, oval, polygon and curve, with a soft edge, round corners, and an area that changes from keyframe to keyframe for rotoscoping. They can be added to each other or cut out of each other.
- A tracker tile follows something in the clip. Text, merged pictures, transforms, corner pins, masks and paint go along with it, or hold it still.
- Paint: draw, clone and erase by finger, in all frames, in one, or from one on. Strokes can go along with a tracker.
- Also: merge with nine ways to mix, transform with motion blur, corner pin, crop, color, blur, any of the effects, channels, backgrounds, and text with everything that titles can do.
- Every setting can have keyframes of its own, with a curve to edit.
- "Make composite" on the Edit page turns several clips that lie over each other into one whose tracks come into the composite one by one.
- Six composites to start from. Own ones can be kept as templates, and some tiles as a group, for use on other clips.
- Not in this version: 3D and particles. A tracker follows one file, so where a track holds several clips, each needs its own.
- Project format 19. Older projects open as before.

## 0.15.1
- AV1 files in 4K no longer stop with "The phone ran out of memory". The encoder kept so many pictures that it needed more than 3.5 GB, and Frame stopped itself at 2 GB. It now needs about 1.5 to 2.4 GB in 4K, and files of the same quality are no larger.

## 0.15
- 37 effects that run on the graphics chip. Blur: even, box, motion, spin, zoom, lens, tilt and shift. Light: glow, rays, star points, halation, lens flare, vignette. Film: grain, wear, old film, video tape. Lens: distortion and color fringes, both ways. Repair: less noise, less noise over time, less flicker, dead pixels, patch, smooth skin, sharper edges, soft clip. Hide: mosaic. Warp: ripple, waves, twirl, bulge, mirror and kaleidoscope. Style: posterize, edges, emboss, newspaper.
- On clips: the Effects tab of the Edit page puts up to 12 on a clip, one after the other, with an order, a switch and a strength for each. On an adjustment clip they work on everything below it. Effects can be copied to another clip.
- As nodes: "+ Node", "Effect…" on the Color page. A mask limits where the effect works, so that a mosaic follows a face or skin is evened out only there.
- All sliders, colors and places of an effect can change over time with keyframes. Places such as the middle of a twirl are dragged in the picture on the Edit page, and tapped on the Color page.
- "Less noise over time" follows movement from frame to frame and keeps details. It compares frames that follow each other, so a paused picture shows it only after playing.
- Your own effects, written as text or opened from a file. EFFECTS.md explains the language. Frame says which line is wrong.
- Motion tab: round corners, a border and a shadow for clips that do not fill the frame, and "Several clips at once…", which shares the frame between the clips on several tracks, with or without gaps.
- Not in this version: masks for the effects on the Edit page (use a node or an adjustment clip), effects on titles, and finding faces by itself (a subject mask does that).
- Project format 18. Older projects open as before.

## 0.14
- The Deliver page makes files of many kinds: H.265, H.264 and AV1 video, ProRes for other programs, every frame as a PNG, TIFF or EXR picture, and only the sound as WAV, AAC or FLAC.
- Ready-made settings for YouTube, TikTok, Instagram, X, a master file and a file for review. Your own can be kept under a name.
- Queue: "Add to the queue" collects several files to make one after the other, each from the project as it was at that moment. A file can be stopped, started again, played and shared from its place in the list.
- Size from 720p to 4K, another shape such as 9:16 or 1:1, cut to fill it or with bars, another frame rate, and the amount of data for each second. The page says how large the file will be.
- Only a part: "Start here" and "End here" take the playhead. "A file for each clip" exports the clips of the lowest picture track one by one.
- The time, the clip's name and a text of your own can be written into the picture.
- Subtitles in a file beside the video start with the exported part.
- When the phone gets warm, exporting slows down before Android does it, and waits when it gets hot. The list says so.
- After an export the message offers to play or share the file.
- Not in this version: in ProRes only 4:2:2, without transparency. AV1 is made by the processor on phones whose chip cannot, which takes long. A change of the frame rate repeats or leaves out frames.
- The project format stays 17.

## 0.13
- The Audio page is a mixer: a strip for every track and for the main mix, with a fader, a meter, mute and solo. The bar beside a meter shows how much a compressor or limiter turns down. Faders and effects can be changed while it plays.
- Submixes: "+ Submix" makes one, and "Goes to" in a track's effects sends the track there, so that several tracks can be treated as one.
- Effects for tracks, submixes, the main mix and single clips (the new Sound tab on the Edit page): a six-band equalizer with points to drag, compressor, limiter, noise gate, de-esser, hum remover, pitch, delay and reverb, and left and right. "Ready-made…" has starting points, such as a clear voice.
- Loudness: the page shows LUFS and the true peak while it plays. "Loudness…" measures the whole timeline faster than it plays and can bring it to -14, -16, -23 or -24 LUFS. The message after an export says how loud the video became.
- Voice-over: "Record" counts down from three and records while the timeline plays. The recording is put exactly where it was spoken and is kept in Recordings/Frame. You can choose the microphone, and hear yourself with headphones. Frame asks for the microphone the first time.
- Clips with sound show their waveform on the Edit page.
- The sound is worked out with 32-bit floating point numbers all the way, on the exact sample, and the export goes through the same mixer as the playback. What an effect takes in time is made up for on all other tracks. A cut through one recording is not heard, also with effects on it.
- Not in this version: effects of a clip that change over time, sound on more than two channels, and other makers' plug-ins. An echo that is still sounding when the timeline ends is cut off there.
- Project format 17. Older projects open as before.

## 0.12
- Transitions: dissolve, light dissolve, through a color, wipe, circle, push, slide over, zoom through and blur through. "+ Transition" puts one on the cut nearest to the playhead, or on the chosen clip. The Transitions tab sets its length, direction, color, soft edge and movement. A tap on its mark on the timeline opens it again.
- A transition uses what the files hold beyond the cut. Where there is too little left, the first or last frame stands still. The sound of both clips fades across with the picture. At an end where no clip follows, the clip fades in or out.
- Titles: "+ Title" shows eleven templates, among them names, a chapter, a quote, credits and text on a curve. A title can hold several texts, and each can be dragged, enlarged and turned with fingers in the picture.
- Text: the phone's own fonts and imported .ttf and .otf files, weight, spacing, gradient, outline, shadow and background. Chosen letters can have their own color, size and weight. Android's spelling check and emoji work while writing.
- Animated text: fade, rise, drop, from the sides, grow, shrink, sharpen and typewriter, at once or by line, word or letter, for the way in and the way out. A title can be kept as your own template.
- Subtitles: a track of their own above everything, written by hand or imported from .srt and .vtt files. They can be saved as either again, with the times unchanged. Deliver puts them into the picture, into a file beside the video, or both.
- Titles are drawn for the size of the video, so they are as sharp in 4K as the frame allows.
- Not in this version: Lottie animations. In subtitles only bold, italic, underlined and colored letters are kept from a file, not places on the screen. Looks belong to the whole track of subtitles.
- Project format 16. Older projects open as before.

## 0.11.1
- Compound clips: choose several clips on the Edit page and press "Make compound". They become one clip that can be cut, trimmed, moved, graded, faded and put into a corner as a whole. Open shows what is inside, with every grade and mask as it was, and "Back to" or the back gesture leads out again. "Take apart" puts the clips back.
- A timeline can also be shown as a clip in another one: tap the timeline's name, then "Put another timeline in here…".
- Adjustment clips: "+ Adjustment" lays a clip without a picture over what is chosen. Its nodes work on everything below it. Opacity makes it weaker, and crop limits it to a part of the frame.
- Color clips: "+ Color" adds a plain color, a gradient, color bars or grey steps.
- Trim while playing: choose a clip and press "Trim while playing". L plays on from the cut, past where the clip ends now, J plays back, K stops, and the cut goes along. Again L or J is twice as fast, up to four times. −1 and +1 move by a frame, Set keeps the cut as one step to undo. The keys J, K and L of a keyboard work too.
- Changing how a timeline treats color also changes its compound clips.
- Not in this version: a compound clip has no speed of its own. Change the speed of the clips before or inside. Subject masks, tracking and the stabilizer work on clips from files, so use them inside of the compound clip. Copies of a compound clip share what is inside. While you trim, compound clips and clips with a speed of their own play only forwards at normal speed. An adjustment works on the finished picture, so in an HLG timeline its grade can look slightly different on the phone's screen than in the file.
- Project format 15. Older projects open as before.

## 0.11
- Edit page: under the tracks, a chosen clip now has three tabs: Clip, Motion and Speed.
- Trimming: the "Dragging" button chooses what a finger does. Trim works as before. Roll moves a cut between two clips, Slip shows another part of a clip in the same place, and Slide moves a clip along between its neighbours. While you drag, the two frames at the cut are shown side by side.
- Speed: from 5% to 1600%, with as many parts of different speed in a clip as you like. The change from one to the next can be spread out and follow a curve of your own. Freeze frames, and clips that run backwards.
- The sound follows the speed, higher or lower, as on a tape. It is silent in a freeze.
- Slow parts blend neighbouring frames in the export. This can be switched off.
- Motion: zoom, position, turn, crop with soft edges, mirror and opacity, with sliders or with fingers on the picture. Picture in picture puts a clip into a corner over the one below.
- Keyframes for every one of these, with a curve editor: drag keys, double-tap to add one, and choose how one leads to the next.
- Where a clip that was moved had soft or turned edges over another one, they are blended cleanly. This also mends a thin dark line around steadied clips on upper tracks.
- Not in this version: compound clips, adjustment clips, plain colors and gradients as clips, and trimming while playing. They come in 0.11.1. The preview shows slow parts without blended frames, and fewer frames of clips that run backwards.
- Project format 14. Older projects open as before.

## 0.10
- HDR: a timeline can be graded for HDR10, with highlights up to 600, 1000, 2000 or 4000 nits, or for HLG (Color page, Look tab, "The timeline is graded for"). On a phone with an HDR screen the picture is shown in HDR.
- HLG and HDR10 clips keep their own highlights. Log clips get highlights up to the peak. Normal video, LUTs and pictures without a transform are laid in as normal video, with their white at 203 nits.
- Export asks which kind of video to make. One grade can be saved as HDR10, HLG and normal video. HDR10 files name the peak they were made for.
- "This clip, only in HDR10" on the Nodes tab holds nodes that only that kind of video gets. The same goes for HLG and, once a timeline has been HDR, for normal video.
- Scopes measure 14 times as many pixels, on the graphics chip. Tap a scope to choose parade, waveform, histogram, vectorscope or the new CIE color chart. For HDR they are marked in nits.
- New View button over the picture: false color, stripes on highlights, frame lines from 2.39:1 to 9:16, safe areas and larger scopes. None of these reach an export.
- With a screen connected over USB-C, Frame can show the picture alone there. It can be switched off under View.
- "Check this phone" also tries HDR10 and HLG.
- Not in this version: Dolby Vision, which needs a license, HDR10+, and a measured brightest spot in HDR10 files. While a still is compared, the picture is shown as normal video. How blend modes mix two clips differs between HDR and normal video.
- Project format 13. Older projects open as before.

## 0.9.6
- New for subject masks: Fill a spot and Cut a spot, on the Masks tab under "Mend the mask" once the subject is tracked. For a hole or a piece of background that taps do not mend, press one of them and circle the place in the picture with a finger.
- The spot follows the subject through the clip by itself, both ways. In every frame it also compares colors, so that it stays on the subject and off the background when the subject turns. "All of the loop" takes the whole loop instead.
- Where a spot slips, go to that frame and drag it or its corners, as with any window that follows motion.
- A node holds 4 masks and spots together.
- Not in this version: background of exactly the subject's color beside the loop can still come along. Cut it out with a second spot.
- Project format 12. Older projects open as before.

## 0.9.5
- Subject masks: skin in front of a wall of nearly the same color no longer drops out so easily. The model was only half sure there, and Frame left out everything below the half. New masks now take in places that are nearly half sure.
- New slider, Take in unsure places: higher fills in missing shoulders, faces and fingers, lower keeps more of the background out. It works at once, without tracking again. Masks from before start at 0, which is how they looked.
- After a tap, question marks show larger places where the model is not sure. Tap those that belong to the subject before tracking.
- Rec.709 output: strong, bright colors keep more of their color, as with a color space transform in other grading programs. Greys are the same as before.
- Clips that were already graded keep their look, as "Rec.709, before 0.9.5" in the list of outputs. Choose Rec.709 there for the new one. Clips without a grade change over by themselves.
- Not in this version: loose hair and a hair clip far from the head can still be left out.
- Project format 11. Older projects open as before.

## 0.9.4
- Subject masks: many taps no longer make the mask worse. With 8 taps on a frame the model missed about twice as much of the person. Frame now gives it at most 7, and a "Not this" tap only while the mask covers its place.
- Masks that were tracked with 8 taps or with "Not this" taps stay as they are until "Track again for a better mask" is pressed on the Masks tab.
- Not in this version: a shoulder in front of a wall of nearly the same color can still be cut short by the model. Add a tap on the missing part.

## 0.9.3
- Subject masks: part of a shoulder or hand could drop out, and a patch of wall could be lit, where the two had a similar color. This came with the new edge of 0.9.2, which looked too far around itself. It now looks half as far, and where the mask model is sure, its mask stands.
- Loose hair at 50% now looks as far as 0% did before, and 100% as far as 50% did.
- Color wheels: only the wheel and its bar react to touch. Beside the wheel the page scrolls, also at the end of the Masks tab. The empty parts of the warper no longer hold on to a touch either.
- Not in this version: where the mask model itself loses part of the subject, that frame still needs a tap.

## 0.9.2
- Sharper subject masks: the subject is now fully inside its mask up to the edge, where it used to turn grey, and less of the background glows around it. This also holds for masks that were tracked before, without tracking again.
- Finer edges around hair, with a new slider, Loose hair: higher finds strands further from the head, lower keeps the background cleaner.
- Not in this version: strands far away from the head, or background seen through thin hair, can still end up on the wrong side.
- Project format 10. Older projects open with the same settings, but grades with a subject mask look a little stronger near its edge.

## 0.9.1
- Fixed: 10-bit videos were taken for S-Log3 when nothing in the file said otherwise. Frame now sets Recorded as from what the file says: Sony's own data first, then the color tags, then the marks that phones leave. A file that says nothing is taken for normal video.
- HDR10 and HDR10+ videos, which Galaxy phones record, are recognized and have their own setting, HDR10 (PQ video). Before, they were taken for S-Log3 or Samsung Log.
- Recorded as has a new button, Read from the file, on the Look tab and for several clips at once on the Media page. Clips that are already in a project keep their setting until you use it.
- Normal video keeps its look with the Transform switch off, instead of turning flat and grey.

## 0.9
- Windows that follow motion: on the Color page, open Masks, put an oval, box, polygon or curve around something and tap Track. The window goes along with it, forward and back from that frame.
- Choose what it goes along with: left and right, up and down, zoom, turn and perspective. This can be changed after tracking.
- Where a track ends because the thing was covered or gone, go there, move the window back onto its place and track on. Moving the window changes the whole track, or only from there on.
- A gradient follows the movement of the whole picture.
- New Stabilize tab on the Color page: takes the shaking out of a handheld shot, by position, also zoom and turn, or also tilt. Smoothness, strength and the most the picture may be enlarged have sliders, and Hold the camera still locks the view.
- With the usual settings no black edges show. Frame enlarges the picture only as much as a clip needs, up to 25%, and says how much that is.
- Masks and tracks stay on their subject in a steadied picture, and exports match the preview.
- The areas of a mask take two rows instead of three, and Whole picture is now called Everything.
- Not in this version: the phone's own motion sensor data for steadying Samsung clips, and an AI fallback when a window is lost. For people who turn around or are often covered, a Subject mask holds better.
- Project format 9. Older projects open with the same picture.

## 0.8
- Subject masks: on the Color page, open Masks, add a mask and choose Subject. Tap a person or thing, and the mask follows it through the clip, forward and back from the frame you tapped.
- Up to eight taps on one frame: add what is still missing, such as hair or hands, or switch to Not this and tap what does not belong. Tap a dot to take it away.
- Where the mask goes wrong, tap that frame to correct it and track again. Only the stretch around the correction is redone.
- Tracking runs in the background with its progress and a Stop button. Finished masks are kept as files, so playing, undoing and exporting use them without tracking again.
- The mask's edge follows the edges in the picture, with sliders to shrink or grow it, soften it and calm flicker. Subject masks can be inverted, combined with other masks and a color key, and used by several nodes.
- Export asks first when a subject was not tracked all the way.
- This needs the Snapdragon 8 Gen 3 (as in the Galaxy S24 Ultra) for now, and the mask model, 77 MB, downloaded once. The ⋮ menu can delete the model.
- Not in this version: painting a mask with a brush, picking only the face, hair or skin, subject masks on the Edit page, and other phones' AI chips.
- The time beside the play button shows the timeline's length again on narrow screens.
- Fixed: jumping to a frame just before a keyframe could land after it in some recordings.
- Project format 8. Older projects open with the same picture.

## 0.8-test3
- Fixed: the speed test stopped after downloading 40 MB with "Entry at offset zero has invalid LFH signature". The download was fine, but Android's own zip reader refuses these model files. Frame now reads them itself.
- If one model does not load, the test goes on with the others.

## 0.8-test2
- Fixed: the subject mask speed test did not open ("The clip has no more frames here"). It looked at the place where clips were last added, which is the end of the clip, instead of at the playhead.
- Close to the end of a clip, the test now starts earlier, so that ten seconds are left to follow.

## 0.8-test
- A speed test for the coming subject masks, in the ⋮ menu of the Color page. Tap a person or thing, and Frame follows it for 10 seconds on the AI chip, the graphics chip and the processor, and writes a report.
- The model for this (77 MB) is downloaded when the test first runs. This is the only thing Frame uses the internet for.
- A smaller app file, because the libraries inside are now compressed.

## 0.7
- Nodes tab: Frame's own color space transform is now the last step of the graph. It shows from what to what it converts and has its own switch, and it is the same setting as on the Look tab. With it and all nodes off you see the log picture.
- Fixed: a picture could be converted to Rec.709 twice, with a Color space node on the whole timeline over a clip that had its own output, or after choosing an output on the Look tab.
- One + Node button beside the graph, with everything that can be added in one list.
- Wheels tab: the same wheels as bars for each channel, log wheels with adjustable ranges, and HDR wheels with six zones of brightness and one for everything.
- Adjust tab: color boost and an RGB mixer.
- Curves tab: saturation by brightness and saturation by saturation.
- Warper tab: a net over the color circle, a net of color and brightness, and strokes that pull one color to another. Find a color shows where a color of the picture lies.
- Effects tab: blur, sharpen, midtone detail and mist.
- Masks: polygons and curves with corners to drag, softness inside and outside the edge, keys by red, green and blue or by tapped colors, and cleaning of a key: clean outside and inside, remove specks, shrink or grow, blur.
- A node can work where the masks of other nodes are, added together, taken away or only where they meet.
- All new sliders, wheels, curves, nets and masks can have keyframes.
- Project format 7. Older projects open with the same picture.

## 0.6
- Nodes tab on the Color page: a grade is now a graph of nodes. Add nodes after, before, in parallel, as a layer, or outside another node's masks. Every node can be switched off, named, copied, reset, deleted and mixed in by strength. Below the graph all nodes are listed in the order they run.
- A node can work only inside its masks. Before, a mask only limited its own corrections, and that is still the default.
- Color space node: from any of the log types to any other, or to a Rec.709 picture with highlights rolled off. One that makes the finished picture replaces the clip's output, so switching it off shows the log picture.
- White balance node: goes first in the graph and starts Pick white straight away.
- Keyframes on every setting of a node, masks and curves included, with even, smooth, slow start, slow end, hold or your own curve in between. They stay on their picture when the clip is moved or cut.
- Gallery tab: versions of a grade for one piece or shared by all pieces of a clip, copy, paste and add after, groups of clips with nodes before and after their own, stills with wipe and side by side, and saving the grade as a .cube LUT with 65 or 33 points.
- Nodes over the whole timeline.
- Look tab: the timeline has a color space for its nodes and a usual output. Each clip can follow it or have its own. Color management can be switched off to do everything with nodes.
- Look tab, Read a color: shows the camera's own code values under a finger, and the color tags in the file.
- Grades from earlier versions become one node with the same picture. Project format 6.

## 0.5.2
- New Rec.709 output with full blacks and more contrast in the shadows: S-Log3 is tone mapped to 100 nits and goes out through the Rec.709 camera curve for a gamma 2.4 screen.
- Strong colors inside Rec.709 keep their full strength. Before, they were softened well before the limit.
- Clips that were already graded keep the old output, which is still there on the Look tab as "Rec.709, before 0.5.2". Clips without a grade change to the new one. Project format 5.
- Pick white on the Adjust tab: tap something that should be white or grey, and Frame sets temperature and tint.
- Temperature reaches further towards blue, for warm indoor light.
- Clip details say whether the file is flagged as full or video range.

## 0.5.1
- Fixed: a clip dragged over another one on a new video track took the other clip's sound away. Its sound now goes to a free audio track, or a new one.
- Fixed: duplicating a clip could cut into the sound of the next clip if that started before its picture.
- Dragging a clip by its sound now moves the sound between audio tracks.
- Proxies are made only when you ask: for one clip, the chosen clips or all of them. A switch on the Media page makes them automatically instead.
- Stop on the Media page and on the notification ends all proxy work, and it stays ended when Frame is opened again.
- Swiping Frame away from the recent apps ends it too. Only an export or a card copy carries on.
- Clips without a proxy are marked. They open, play and can be graded from the camera file, less smoothly.
- The small pictures for scrubbing are made only for the clips in view on the Media page, before any proxies.

## 0.5
- Edit page with as many video and audio tracks as you like. Every track can be locked, hidden or muted, played alone, and chosen as the one new clips go to.
- In and out points on a clip, then insert, overwrite, replace, on top or append.
- On the timeline: hold and drag to move clips in time and between tracks, drag the edges to trim, split, lift, delete with or without closing the gap, duplicate, and close gaps. Linked sound follows its picture; switch Linked off for J and L cuts.
- Opacity, nine blend modes and Fill the frame for each clip. Clips stacked on each other play and export together.
- Markers with notes and colors, snapping, and pinch to zoom the timeline.
- Several timelines in one project, with their own size (wide, vertical, 4:5, square) and frame rate.
- Reset zoom button on the picture.
- Fixed: dragging across a thumbnail stopped when a proxy made progress, and short clips repeated the same few pictures. There are 40 pictures per clip now.
- Color page: a clip that is alone fills the viewer, whatever the timeline's shape.
- Project format 4; older projects open and a copy of the old file is kept.

## 0.4
- Media page: every clip of the project in one pool, with bins, smart bins that fill themselves, search, filters, star ratings and Good or Rejected tags.
- Thumbnails or a list. Drag across a thumbnail to run through the clip, tap it to watch it, hold it to choose several.
- Details of each clip: camera, lens, date, timecode and format, as far as the file has them.
- Import of a whole folder or card. Missing files are marked, and found again one by one or by importing their folder.
- Card copy: every file is copied, read back and compared by SHA-256, and Frame says the copy is safe only when all match.
- Clips can be matched with a separate sound recording by their sound.
- Proxies per clip: 1080p, full size, or the original where the phone can play it.
- Pinch to zoom into the picture and drag to move around. When paused on a proxy clip, the close-up comes from the original.
- The picture fills its space on every page.
- Clips taken off the timeline stay in the pool. Project format 3; older projects open and a copy of the old file is kept.

## 0.3
- Pages: Media, Cut, Edit, Color, Audio and Deliver. Media, Cut and Audio are still empty.
- The Color page shows each clip as large as it fits, upright clips get more room, and the picture can fill the screen.
- Switches on the picture for the scopes, the grade and the color transform.
- Undo without a limit, also for imports, recording type and levels.
- New project format with timelines, tracks and grade nodes. Projects from 0.1 and 0.2 open and a copy of the old file is kept.
- Saving moved off the main thread. A damaged project goes back to its backup.
- The color engine is a chain of passes, within 1 code value (10-bit) of version 0.2.
- An export says how long it took.

## 0.2
- Timeline editing with sound, 16 recording types including Samsung Log, masks and hue curves.

## 0.1
- Color page for Sony S-Log3.
