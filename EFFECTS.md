# Effects as text

All of Frame's effects are written in a small language, and so can yours be. In the app: Effects tab or "+ Node", "Effect…", "Own effects…". There you can open a text file, write one, or begin with a copy of one of Frame's effects. An effect lives on the phone it was added to. A project remembers its name and settings, and shows the picture without it on a phone that does not have it.

    effect "My tint" Own
    says "Pulls the picture toward one color."
    number amount "Strength" 0 1 .5
    color tint "Color" 1 .8 .5
    picture {
        vec3 c = image(uv);
        return mix(c, code(luma(light(c)) * tint), amount);
    }

## Lines

| Line | What it does |
| --- | --- |
| `effect "Name" Group` | The first line. Effects of one group stand together in the list. |
| `says "…"` | A sentence for the list. |
| `number name "Label" lowest highest start` | A slider. |
| `switch name "Label" on` | On or off, 1 or 0 in the code. |
| `choice name "Label" "One" "Two"` | Buttons. The code gets 0, 1 and so on. |
| `color name "Label" red green blue` | A color, each part from 0 to 1. |
| `point name "Label" across down` | A place in the picture, from 0 0 at the left top to 1 1. |
| `soft name = size` | The picture made soft. The size is a share of the picture's height and can use settings, as in `amount*amount*.05`. With `of other` at the end it softens another part. Wide blurs cost little here. |
| `pass name { … }` | A picture in between. `pass name 4 { … }` makes it 4 times smaller, which is faster (1, 2, 4, 8, 16, 32 or 64). |
| `code { … }` | Functions that all parts can use. |
| `remember name` | Keeps the part of that name for the next frame, see below. |
| `picture { … }` | The last part: the finished picture. |
| `// …` | A note that is left out. |

Names begin with a small letter and have only letters and digits, with one `_` at the end if they would be taken otherwise. An effect can have up to 24 settings and 16 parts.

## Code

The code between the braces is GLSL ES 3.00 and returns a `vec3`. It can use:

- `uv`: the place being drawn, from 0 to 1, with the left top at 0 0.
- `image(place)`, and every `soft` or `pass` above by its name: the color there, blended between pixels. `image_near(place)` takes the nearest pixel, which is faster.
- all settings by their names.
- `pixel`: the size of one pixel, `aspect`: width divided by height, `time`: seconds, `seed`: another number for each frame.
- `light(c)` and `code(c)`: from code values to light and back. Grey is 0.18 as light. Colors are S-Log3 / S-Gamut3.Cine code values on the way in and out, whatever the clip was recorded in. In those black is about 0.09, grey 0.41 and the white of normal video 0.6. Add up light, such as glows, as light.
- `luma(c)`: brightness, `split(c)` and `join(c)`: brightness and two color differences and back.
- `turn(vec, turns)`, `hash(vec2)`: a random number from 0 to 1, `noise(vec2, seed)`: a smooth one.

An effect that uses `time` or `seed` is drawn anew for every frame.

## Remembering

With `remember picture`, or the name of a `pass`, `last(place)` reads what that part made for the frame before, and `known` says whether there is one. There is none on the first frame and after a jump, so check `known` first. A paused picture has no frame before it.

If something is wrong with a text, Frame says in which line, or shows what the phone's graphics chip has to say.
