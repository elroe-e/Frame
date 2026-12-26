package app.frame.color

/** Frame's own effects, in the language that EFFECTS.md explains. */
internal const val EFFECTS = """
effect "Blur" Blur
says "Makes the picture soft, evenly in all directions."
number size "Size" 0 1 .35
soft far = size*size*.1
picture { return far(uv); }

====
effect "Box blur" Blur
says "Averages a square around each place."
number wide "Across" 0 1 .3
number high "Up and down" 0 1 .3
soft fine = (wide*wide + high*high)*.0045
pass one { vec3 s = vec3(0.0); for (int i = -10; i <= 10; i++) s += fine(uv + vec2(wide*wide*.1*float(i)/10.0/aspect, 0.0)); return s/21.0; }
picture { vec3 s = vec3(0.0); for (int i = -10; i <= 10; i++) s += one(uv + vec2(0.0, high*high*.1*float(i)/10.0)); return s/21.0; }

====
effect "Motion blur" Blur
says "Smears the picture in one direction, as a fast camera does."
number length "Length" 0 1 .3
number angle "Direction" -180 180 0
code {
    vec2 way(float share) { float a = radians(angle); return vec2(cos(a)/aspect, sin(a))*length*length*.3*share; }
}
pass one { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += image(uv + way((float(i) - 2.5)/216.0)); return s/6.0; }
pass two { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += one(uv + way((float(i) - 2.5)/36.0)); return s/6.0; }
picture { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += two(uv + way((float(i) - 2.5)/6.0)); return s/6.0; }

====
effect "Spin blur" Blur
says "Smears the picture around a point."
number amount "Amount" 0 1 .3
point middle "Middle" .5 .5
code {
    vec2 about(vec2 p, float share) { vec2 d = turn((p - middle)*vec2(aspect, 1.0), amount*amount*.15*share); return middle + d/vec2(aspect, 1.0); }
}
pass one { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += image(about(uv, (float(i) - 2.5)/216.0)); return s/6.0; }
pass two { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += one(about(uv, (float(i) - 2.5)/36.0)); return s/6.0; }
picture { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += two(about(uv, (float(i) - 2.5)/6.0)); return s/6.0; }

====
effect "Zoom blur" Blur
says "Smears the picture away from a point, as when a lens zooms."
number amount "Amount" 0 1 .3
point middle "Middle" .5 .5
code {
    vec2 out_(vec2 p, float share) { return middle + (p - middle)*exp(amount*amount*.7*share); }
}
pass one { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += image(out_(uv, (float(i) - 2.5)/216.0)); return s/6.0; }
pass two { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += one(out_(uv, (float(i) - 2.5)/36.0)); return s/6.0; }
picture { vec3 s = vec3(0.0); for (int i = 0; i < 6; i++) s += two(out_(uv, (float(i) - 2.5)/6.0)); return s/6.0; }

====
effect "Lens blur" Blur
says "Out of focus as a lens does it: bright points become discs. Use a mask to keep someone sharp."
number size "Size" 0 1 .4
number bright "Highlights" 0 1 .5
choice shape "Shape" "Round" "5 blades" "6 blades" "8 blades"
number angle "Turn" 0 90 0
soft fine = size*size*.0035
picture {
    float r = size*size*.06, blades = shape < .5 ? 0.0 : shape < 1.5 ? 5.0 : shape < 2.5 ? 6.0 : 8.0;
    vec3 s = vec3(0.0); float n = 0.0;
    for (int i = 0; i < 96; i++) {
        float a = float(i)*2.39996323, d = sqrt((float(i) + .5)/96.0);
        if (blades > 0.0) { float part = 6.28318531/blades, b = mod(a + radians(angle), part) - part*.5; d *= cos(part*.5)/cos(b); }
        vec3 c = light(fine_near(uv + vec2(cos(a)/aspect, sin(a))*r*d));
        float w = 1.0 + bright*bright*30.0*pow(clamp(luma(c), 0.0, 8.0), 1.5);
        s += c*w; n += w;
    }
    return code(s/n);
}

====
effect "Tilt and shift" Blur
says "Sharp only along a line. Makes streets look like models."
number size "Blur" 0 1 .4
point middle "Middle" .5 .5
number angle "Turn" -90 90 0
number wide "Sharp part" 0 1 .25
number fall "Soft edge" 0 1 .4
soft some = size*size*.018
soft far = size*size*.05
picture {
    vec2 d = (uv - middle)*vec2(aspect, 1.0); float a = radians(angle);
    float m = smoothstep(0.0, 1.0, (abs(d.y*cos(a) - d.x*sin(a)) - wide*.5)/(fall*.6 + .001));
    return m < .5 ? mix(image(uv), some(uv), m*2.0) : mix(some(uv), far(uv), m*2.0 - 1.0);
}

====
effect "Glow" Light
says "Bright places shine into what is around them."
number amount "Strength" 0 2 .7
number size "Size" 0 1 .5
number from "Only brighter than" 0 1 .55
color tint "Color" 1 1 1
pass hot 2 { vec3 c = image(uv); return light(c)*smoothstep(from, from + .15, luma(c)); }
soft close = size*size*.02 of hot
soft wide = size*size*.09 of hot
picture { return code(light(image(uv)) + amount*tint*(close(uv)*.6 + wide(uv)*.7)); }

====
effect "Light rays" Light
says "Rays that come from a point, through what is bright."
number amount "Strength" 0 2 .8
number length "Length" 0 1 .6
number from "Only brighter than" 0 1 .6
point sun "From" .5 .1
color tint "Color" 1 .95 .85
code {
    vec2 toward(vec2 p, float share) { return sun + (p - sun)*exp(-length*1.4*share); }
}
pass hot 4 { vec3 c = image(uv); return light(c)*smoothstep(from, from + .1, luma(c)); }
pass one 4 { vec3 s = vec3(0.0); for (int i = 0; i < 8; i++) s += hot(toward(uv, float(i)/64.0))*(1.0 - float(i)/64.0); return s/8.0; }
pass two 4 { vec3 s = vec3(0.0); for (int i = 0; i < 8; i++) s += one(toward(uv, float(i)/8.0))*(1.0 - float(i)/8.0); return s/4.5; }
picture { return code(light(image(uv)) + amount*tint*two(uv)); }

====
effect "Star points" Light
says "Rays around bright points, as a small aperture makes them."
number amount "Strength" 0 2 .8
number size "Length" 0 1 .4
number from "Only brighter than" 0 1 .75
choice rays "Rays" "4" "6" "8" "14"
number angle "Turn" 0 90 20
number color_ "Color fringes" 0 1 .3
pass hot 4 { vec3 c = image(uv); return light(c)*smoothstep(from, from + .1, luma(c)); }
pass star 2 {
    int n = rays < .5 ? 2 : rays < 1.5 ? 3 : rays < 2.5 ? 4 : 7; vec3 s = vec3(0.0); float far = size*size*.5;
    for (int k = 0; k < n; k++) {
        float a = radians(angle) + 3.14159265*float(k)/float(n); vec2 way = vec2(cos(a)/aspect, sin(a));
        for (int i = -24; i <= 24; i++) { float t = float(i)/24.0, u = abs(t); vec3 rainbow = mix(vec3(1.0), .5 + .5*cos(6.28318531*(u*3.0 + vec3(0.0, .33, .67))), color_*u); s += hot(uv + way*t*far)*rainbow*pow(1.0 - u, 3.0); }
    }
    return s*.25;
}
picture { return code(light(image(uv)) + amount*star(uv)); }

====
effect "Halation" Light
says "The red shimmer around bright edges on film."
number amount "Strength" 0 1 .4
number size "Size" 0 1 .4
number from "Only brighter than" 0 1 .55
color tint "Color" 1 .25 .06
pass hot 2 { vec3 c = image(uv); return light(c)*smoothstep(from, from + .2, luma(c)); }
soft wide = size*size*.03 of hot
picture { vec3 c = light(image(uv)); return code(c + amount*tint*max(wide(uv) - c*smoothstep(from, from + .2, luma(image(uv)))*.7, 0.0)); }

====
effect "Lens flare" Light
says "Reflections inside a lens, made by a light at a point."
number amount "Strength" 0 2 .7
point sun "Light" .25 .25
number size "Size" .2 2 1
number ghosts "Reflections" 0 1 .7
number streak "Streak" 0 1 .4
color tint "Color" 1 .85 .65
picture {
    vec2 k = vec2(aspect, 1.0), p = (uv - .5)*k, s = (sun - .5)*k; vec3 f = vec3(0.0);
    float d = length(p - s)/size;
    f += tint*(.35*exp(-d*d*180.0) + .10*exp(-d*7.0) + .035*exp(-pow((d - .28)*22.0, 2.0)));
    f += streak*vec3(.45, .65, 1.0)*.5*exp(-abs(p.y - s.y)*140.0/size)*exp(-abs(p.x - s.x)*2.5/size);
    for (int i = 0; i < 7; i++) {
        float t = -.35 - float(i)*.27, r = (.03 + .055*hash(vec2(float(i), 3.0)))*size, q = length(p - s*t);
        vec3 c = .5 + .5*cos(6.28318531*(hash(vec2(float(i), 7.0)) + vec3(0.0, .33, .67)));
        f += ghosts*mix(tint, c, .5)*.045*(smoothstep(r, r*.93, q)*.7 + .8*exp(-pow((q - r)/(r*.12), 2.0)));
    }
    return code(light(image(uv)) + amount*f*1.5);
}

====
effect "Vignette" Light
says "Darker, or brighter, toward the corners."
number amount "Strength" -4 4 -1.2
number size "Size" 0 1.5 .55
number soft_ "Soft edge" 0 1 .6
number round_ "Roundness" 0 1 .5
point middle "Middle" .5 .5
picture {
    vec2 d = (uv - middle)*2.0*mix(vec2(1.0), vec2(aspect, 1.0)*sqrt(1.0/aspect), round_);
    float m = smoothstep(size - soft_*.5, size + soft_ + .001, length(d)*.75);
    return code(light(image(uv))*exp2(amount*m));
}

====
effect "Film grain" Film
says "Grain that is new in every frame, strongest in the middle tones."
number amount "Strength" 0 1 .35
number size "Size" 0 1 .3
number color_ "In color" 0 1 .3
number dark "In the shadows" 0 1 .5
number bright "In the highlights" 0 1 .3
code {
    float grain(vec2 p, float n) { return (noise(p, seed + n) + noise(p*1.9 + 17.0, seed + n + .5)*.7 - .85)*2.2; }
}
picture {
    vec3 c = image(uv); vec2 p = uv*vec2(aspect, 1.0)*mix(1080.0, 240.0, size);
    float y = luma(c), w = mix(dark, 1.0, smoothstep(.1, .38, y))*mix(1.0, bright, smoothstep(.45, .8, y));
    float g = grain(p, 0.0); vec3 k = vec3(g, grain(p + 31.0, 1.0), grain(p + 67.0, 2.0));
    return c + mix(vec3(g), k, color_)*amount*.06*w;
}

====
effect "Film wear" Film
says "What an old projector does: the frame wanders, the light flickers, dust and scratches."
number weave "Wandering" 0 1 .3
number flicker "Flicker" 0 1 .3
number dust "Dust" 0 1 .3
number scratch "Scratches" 0 1 .2
picture {
    vec2 go = vec2(sin(time*5.1) + .6*sin(time*8.7 + 1.0), cos(time*4.3) + .5*sin(time*11.3))*weave*.004;
    vec3 c = image(uv + go); float f = (hash(vec2(seed, 2.0)) - .5)*.5 + .3*sin(time*17.0);
    vec3 l = light(c)*exp2(f*flicker*.8);
    vec2 p = uv*vec2(aspect, 1.0); float mark = 0.0;
    for (int i = 0; i < 8; i++) {
        float n = float(i); if (hash(vec2(seed, n + 10.0)) > dust*.8) continue;
        vec2 at = vec2(hash(vec2(seed, n + 20.0))*aspect, hash(vec2(seed, n + 30.0))); float r = .001 + .006*pow(hash(vec2(seed, n + 40.0)), 4.0);
        vec2 d = turn(p - at, hash(vec2(seed, n + 50.0))); d.x *= .35 + .65*hash(vec2(seed, n + 60.0));
        mark = max(mark, smoothstep(r, r*.5, length(d) + (noise(p*900.0, n) - .5)*r));
    }
    for (int i = 0; i < 3; i++) {
        float n = float(i), when = floor(time*2.0 + n*.37); if (hash(vec2(when, n + 70.0)) > scratch) continue;
        float x = hash(vec2(when, n + 80.0))*aspect + sin(time*9.0 + uv.y*2.0 + n)*.0015;
        mark = max(mark, smoothstep(.0012, .0003, abs(p.x - x))*.6*(.5 + .5*noise(vec2(uv.y*60.0, seed), n)));
    }
    return mix(code(l), vec3(.62, .60, .56), mark);
}

====
effect "Old film" Film
says "Brown or grey, with grain, soft corners and an unsteady light."
number age "Age" 0 1 .6
number brown "Brown" 0 1 .7
number grain "Grain" 0 1 .5
soft fine = age*.0015
picture {
    vec2 go = vec2(sin(time*6.0), cos(time*4.7))*age*.0025; vec3 c = fine(uv + go); vec3 l = light(c);
    float y = luma(l)*exp2((hash(vec2(seed, 1.0)) - .5)*age*.5);
    vec3 o = mix(l, y*mix(vec3(1.0), vec3(1.25, .98, .62), brown), smoothstep(0.0, .5, age));
    o *= exp2(-2.2*age*smoothstep(.45, 1.1, length((uv - .5)*2.0)*.8));
    vec2 p = uv*vec2(aspect, 1.0)*620.0;
    vec3 k = code(o) + (noise(p, seed) + noise(p*2.1, seed + .5)*.7 - .85)*grain*.16;
    return mix(k, vec3(.41), .12*age);
}

====
effect "Video tape" Film
says "An old video tape: colors that bleed, lines, and a picture that slips."
number amount "Wear" 0 1 .5
number bleed "Color bleeding" 0 1 .6
number lines_ "Lines" 0 1 .4
picture {
    float row = floor(uv.y*480.0)/480.0, w = (noise(vec2(row*37.0, time*7.0), 1.0) - .5)*.003*amount;
    float band = smoothstep(.04, 0.0, abs(fract(uv.y + time*.11) - .5) - .01); w += band*amount*.02*(noise(vec2(row*240.0, seed), 2.0) - .5);
    vec2 p = vec2(uv.x + w, uv.y); vec3 a = split(image(p)), s = vec3(0.0);
    for (int i = -6; i <= 6; i++) s += split(image(p + vec2((float(i) - 2.0)*bleed*.0028, 0.0)));
    s /= 13.0; vec3 c = vec3(mix(a.x, s.x, .35*amount), s.yz*1.15);
    c.x += (noise(vec2(uv.x*320.0, row*480.0), seed) - .5)*.10*amount + band*amount*.05*noise(vec2(uv.x*90.0, row*240.0), seed);
    c.x -= lines_*.045*(.5 - .5*cos(uv.y*480.0*6.28318531));
    return join(c);
}

====
effect "Lens distortion" Lens
says "Bends straight lines, or makes bent ones straight again."
number bend "Bend" -1 1 -.25
number edge "Toward the edge" -1 1 0
number zoom "Zoom" .5 2 1
number color_ "Color fringes" -1 1 0
picture {
    vec2 k = vec2(aspect, 1.0)/length(vec2(aspect, 1.0)), d = (uv - .5)*2.0*k; float r = dot(d, d);
    float s = (1.0 + bend*.5*r + edge*.5*r*r)/zoom; vec2 far = (uv - .5)*s;
    if (color_ == 0.0) return image(.5 + far);
    return vec3(image(.5 + far*(1.0 + color_*.012*r)).r, image(.5 + far).g, image(.5 + far*(1.0 - color_*.012*r)).b);
}

====
effect "Color fringes" Lens
says "Red and blue drift apart toward the edges. The other way it mends a lens that does that."
number red "Red" -1 1 .4
number blue "Blue" -1 1 -.4
number even "Everywhere" 0 1 0
number angle "Direction" -180 180 0
picture {
    vec2 d = uv - .5; float r = dot(d*vec2(aspect, 1.0), d*vec2(aspect, 1.0)), a = radians(angle); vec2 way = vec2(cos(a)/aspect, sin(a))*.01;
    vec2 go = mix(d*r*.06, way, even);
    return vec3(image(uv + go*red).r, image(uv).g, image(uv + go*blue).b);
}

====
effect "Sharpen edges" Repair
says "Sharper edges, without making noise sharper."
number amount "Strength" 0 3 1
number size "Size" 0 1 .25
number leave "Leave noise alone" 0 1 .3
number halo "Bright edges at most" 0 1 .4
soft wide = .0006 + size*size*.008
picture {
    vec3 c = image(uv); float d = luma(c) - luma(wide(uv)), low = leave*.03;
    d = sign(d)*max(abs(d) - low, 0.0); d *= amount; float most = .02 + halo*.15; d = d/(1.0 + abs(d)/most);
    return c + d;
}

====
effect "Soft clip" Repair
says "Rolls off highlights and shadows instead of cutting them."
number high "Highlights from" .3 1 .7
number most "Highlights at most" .4 1.1 .85
number low "Shadows from" 0 .4 .14
number least "Shadows at least" 0 .3 .1
code {
    float over(float v, float from, float end) { float room = max(end - from, .0001); return v <= from ? v : from + room*(1.0 - exp(-(v - from)/room)); }
}
picture {
    vec3 c = image(uv); float h = min(high, most - .001), l = max(low, least + .001);
    for (int i = 0; i < 3; i++) { c[i] = over(c[i], h, most); c[i] = -over(-c[i], -l, -least); }
    return c;
}

====
effect "Less noise" Repair
says "Takes noise out of every frame by itself. Details that look like noise go too."
number light_ "Brightness" 0 1 .4
number color_ "Color" 0 1 .6
number size "Size of the noise" 0 1 .3
number keep "Keep details" 0 1 .3
soft fine = .0007 + size*.0006
soft blotch = .004 + size*.01
picture {
    vec3 a = split(image(uv)), m = split(fine(uv)); float sy = .004 + light_*light_*.09, sc = .004 + color_*color_*.12, step_ = 1.0 + floor(size*2.99);
    float y = 0.0, ny = 0.0, nc = 0.0; vec2 k = vec2(0.0);
    for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) {
        vec2 p = uv + vec2(i, j)*pixel*step_; vec3 b = split(image_near(p)), n = split(fine_near(p)); float far = float(i*i + j*j);
        float d = abs(n.x - m.x)*2.0 + length(n.yz - m.yz), wy = exp(-d*d/(sy*sy) - far*.06), wc = exp(-d*d/(sc*sc)); 
        y += b.x*wy; ny += wy; k += b.yz*wc; nc += wc;
    }
    y /= ny; k /= nc;
    vec3 w = split(blotch(uv)); float same = exp(-pow((length(w.yz - k) + abs(w.x - m.x)*.5)/(sc*.5), 2.0)); k = mix(k, w.yz, same*color_*.7);
    return join(vec3(mix(y, a.x, light_ == 0.0 ? 1.0 : keep*.5), color_ == 0.0 ? a.yz : k));
}

====
effect "Less noise over time" Repair
says "Compares each frame with those before it, so details stay. In a paused picture it shows only after playing."
number amount "Strength" 0 1 .7
number moves "Leave what moves" 0 1 .5
switch follow "Follow movement" on
remember picture
soft calm = .003
pass go 8 {
    if (!known || follow < .5) return vec3(0.0);
    vec2 best = vec2(0.0); float least = 1e9, still = 0.0;
    for (int v = -2; v <= 2; v++) for (int u = -2; u <= 2; u++) { vec2 q = uv + vec2(u, v)*3.0*pixel; still += abs(luma(calm_near(q)) - luma(last_near(q))); }
    for (int j = -4; j <= 4; j++) for (int i = -4; i <= 4; i++) {
        vec2 t = vec2(i, j)*3.0*pixel; float d = length(vec2(i, j))*.0015;
        for (int v = -1; v <= 1; v++) for (int u = -1; u <= 1; u++) { vec2 q = uv + vec2(u, v)*6.0*pixel; d += abs(luma(calm_near(q)) - luma(last_near(q + t))); }
        if (d < least) { least = d; best = t; }
    }
    vec2 from = best; least = 1e9;
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
        vec2 t = from + vec2(i, j)*pixel; float d = length(vec2(i, j))*.0005;
        for (int v = -2; v <= 2; v++) for (int u = -2; u <= 2; u++) { vec2 q = uv + vec2(u, v)*3.0*pixel; d += abs(luma(calm_near(q)) - luma(last_near(q + t))); }
        if (d < least) { least = d; best = t; }
    }
    return vec3(least < still*.6 ? best/pixel : vec2(0.0), 0.0); // noise alone looks like movement too
}
picture {
    vec3 c = image(uv); if (!known) return c;
    vec2 t = floor(go_near(uv).xy + .5)*pixel; vec3 l = last(uv + t), d = vec3(0.0), e = vec3(0.0);
    for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) { vec2 q = uv + vec2(i, j)*pixel; vec3 b = image_near(q) - last_near(q + t); d += b; if (abs(i) + abs(j) < 2) e += b; }
    float m = max(length(d)/25.0, length(e)/5.0 - .012), limit = mix(.12, .015, moves);
    return mix(c, l, amount*.86*(1.0 - smoothstep(limit*.4, limit, m)));
}

====
effect "Less flicker" Repair
says "Evens out light that pulses, such as from lamps or in time-lapse. Works while playing and in the export."
number amount "Strength" 0 1 1
number slow "Over how long" 0 1 .5
switch bands "Moving bands too" off
remember level
pass level 32 {
    float now = 0.0;
    for (int j = 0; j < 9; j++) for (int i = 0; i < 16; i++) { vec2 p = (vec2(i, j) + .5)/vec2(16.0, 9.0); if (bands > .5) p.y = clamp(uv.y + (p.y - .5)*.05, 0.0, 1.0); now += luma(min(light(image_near(p)), 1.0)); }
    now = max(now/144.0, 1e-4); if (!known) return vec3(now, now, 0.0);
    float was = last_near(uv).x, r = now/max(was, 1e-4); if (r > 2.0 || r < .5) return vec3(now, now, 0.0);
    return vec3(mix(was, now, 1.0/(2.0 + slow*slow*60.0)), now, 0.0);
}
picture { vec3 l = level(uv); return code(light(image(uv))*mix(1.0, l.x/max(l.y, 1e-4), amount)); }

====
effect "Dead pixels" Repair
says "Mends single points that are stuck bright, dark or in one color."
number strict "Find more" 0 1 .5
picture {
    vec3 c = image_near(uv), high = vec3(-9.0), low = vec3(9.0), s = vec3(0.0);
    for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) { if (max(abs(i), abs(j)) < 2) continue; vec3 b = image_near(uv + vec2(i, j)*pixel); high = max(high, b); low = min(low, b); s += b; }
    vec3 most = vec3(mix(.12, .015, strict)); bvec3 up = greaterThan(c, high + most), down = lessThan(c, low - most);
    return any(up) || any(down) ? s/16.0 : c;
}

====
effect "Patch" Repair
says "Covers a place with another one, and matches its color. Good for a spot, a sign or a microphone."
point spot "Cover" .5 .5
point from_ "Take from" .65 .5
number size "Size" .01 .5 .08
number edge "Soft edge" 0 1 .4
switch fit "Match the color" on
picture {
    vec2 k = vec2(aspect, 1.0); float d = length((uv - spot)*k)/size, m = 1.0 - smoothstep(1.0 - edge*.8, 1.0, d); vec3 c = image(uv);
    if (m <= 0.0) return c;
    vec2 go = from_ - spot; vec3 add = vec3(0.0); float n = 0.0;
    if (fit > .5) { for (int i = 0; i < 24; i++) { float a = float(i)*.261799388; vec2 r = vec2(cos(a), sin(a))*1.05, q = spot + r*size/k; float w = 1.0/(.02 + dot(r - (uv - spot)*k/size, r - (uv - spot)*k/size)); add += (image(q) - image(q + go))*w; n += w; } add /= n; }
    return mix(c, image(uv + go) + add, m);
}

====
effect "Smooth skin" Repair
says "Evens out skin and keeps its fine texture. Together with a mask it stays on a face."
number amount "Strength" 0 1 .5
number size "Size" 0 1 .4
number grain "Keep texture" 0 1 .4
switch only "Only skin tones" on
soft fine = .0012
soft some = .001 + size*.003
picture {
    vec3 c = image(uv), m = some(uv); vec3 s = vec3(0.0); float n = 0.0, r = .004 + size*.016;
    for (int i = 0; i < 40; i++) { float a = float(i)*2.39996323, d = sqrt((float(i) + .5)/40.0); vec3 b = some_near(uv + vec2(cos(a)/aspect, sin(a))*r*d); vec3 t = b - m; float w = exp(-dot(t, t)*900.0); s += b*w; n += w; }
    vec3 o = s/n + (c - fine(uv))*mix(.4, 1.0, grain) + (fine(uv) - m)*grain*.5; float w = amount;
    if (only > .5) { vec3 q = split(m); float a = atan(q.z, q.y), far = abs(atan(sin(a - 2.15), cos(a - 2.15))); w *= (1.0 - smoothstep(.35, .8, far))*smoothstep(.006, .02, length(q.yz)); }
    return mix(c, o, w);
}

====
effect "Mosaic" Hide
says "Large blocks. With a mask that follows a face or a number plate it hides them."
number size "Size of the blocks" 0 1 .35
choice shape "Shape" "Squares" "Hexagons"
soft wide = (.004 + size*size*.12)*.3
picture {
    float s = .004 + size*size*.12; vec2 k = vec2(aspect, 1.0), p = (uv - .5)*k;
    if (shape < .5) return wide((floor(p/s) + .5)*s/k + .5);
    vec2 h = vec2(1.0, 1.7320508)*s, a = mod(p, h) - h*.5, b = mod(p - h*.5, h) - h*.5; vec2 q = dot(a, a) < dot(b, b) ? a : b;
    return wide((p - q)/k + .5);
}

====
effect "Ripple" Warp
says "Rings that spread from a point, as in water."
number amount "Height" 0 1 .3
number size "Distance" 0 1 .4
number speed "Speed" -2 2 .5
number fade "Fades out" 0 1 .4
point middle "Middle" .5 .5
picture {
    vec2 k = vec2(aspect, 1.0), d = (uv - middle)*k; float r = length(d), w = .02 + size*size*.3;
    float h = sin((r/w - time*speed*2.0)*6.28318531)*amount*w*.18*exp(-r*fade*4.0);
    return image(uv + (r > 1e-5 ? d/r : vec2(0.0))*h/k);
}

====
effect "Waves" Warp
says "Bends the picture in waves."
number amount "Height" 0 1 .25
number size "Length" 0 1 .5
number speed "Speed" -2 2 .5
number angle "Direction" -180 180 0
picture {
    float a = radians(angle), w = .03 + size*size*1.2; vec2 k = vec2(aspect, 1.0), p = uv*k, along = vec2(cos(a), sin(a));
    return image(uv + vec2(-along.y, along.x)*sin((dot(p, along)/w - time*speed)*6.28318531)*amount*w*.15/k);
}

====
effect "Twirl" Warp
says "Turns the picture around a point, more toward the middle."
number amount "Turns" -2 2 .5
number size "Size" 0 1.5 .5
point middle "Middle" .5 .5
picture { vec2 k = vec2(aspect, 1.0), d = (uv - middle)*k; float s = 1.0 - smoothstep(0.0, max(size, .001), length(d)); return image(middle + turn(d, amount*s*s)/k); }

====
effect "Bulge" Warp
says "Blows a place up, or pulls it in."
number amount "Strength" -1 1 .5
number size "Size" 0 1.5 .5
point middle "Middle" .5 .5
picture { vec2 d = uv - middle; float r = length(d*vec2(aspect, 1.0))/max(size, .001); return image(middle + d*(r < 1.0 ? mix(1.0, 1.0 - amount*.7, pow(1.0 - r*r, 2.0)) : 1.0)); }

====
effect "Mirror" Warp
says "One side again on the other, or many times around a point."
choice how "Kind" "Left to right" "Right to left" "Top to bottom" "Bottom to top" "Kaleidoscope"
number parts "Parts of the kaleidoscope" 2 16 6
number angle "Turn" -180 180 0
point middle "Middle" .5 .5
code {
    vec2 back(vec2 p) { return 1.0 - abs(1.0 - mod(p, 2.0)); }
}
picture {
    vec2 d = uv - middle;
    if (how < .5) return image(back(middle + vec2(-abs(d.x), d.y)));
    if (how < 1.5) return image(back(middle + vec2(abs(d.x), d.y)));
    if (how < 2.5) return image(back(middle + vec2(d.x, -abs(d.y))));
    if (how < 3.5) return image(back(middle + vec2(d.x, abs(d.y))));
    vec2 k = vec2(aspect, 1.0), p = d*k; float part = 6.28318531/floor(parts + .5), a = mod(atan(p.y, p.x) - radians(angle), part); a = abs(a - part*.5) + radians(angle);
    return image(back(middle + vec2(cos(a), sin(a))*length(p)/k));
}

====
effect "Posterize" Style
says "Only a few steps of brightness and color."
number steps "Steps" 2 24 6
number soft_ "Soft steps" 0 1 .1
number color_ "Colors too" 0 1 1
code {
    float few(float v, float n) { float x = v*n, f = fract(x); return (floor(x) + smoothstep(.5 - soft_*.5 - .001, .5 + soft_*.5 + .001, f))/n; }
}
picture {
    vec3 c = clamp((image(uv) - .093)/.65, 0.0, 1.0); float n = floor(steps + .5), y = luma(c);
    vec3 all = vec3(few(c.r, n), few(c.g, n), few(c.b, n)), one = c + few(y, n) - y;
    return mix(one, all, color_)*.65 + .093;
}

====
effect "Edges" Style
says "Lines where the picture changes, as if it were drawn."
number amount "Strength" 0 3 1
number size "Width" 0 1 .2
number over_ "Over the picture" 0 1 0
switch paper "Dark lines on white" off
color ink "Color" 1 1 1
soft fine = .0006 + size*size*.004
picture {
    vec2 r = (1.0 + size*size*5.0)*pixel; float g[9]; int n = 0;
    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) g[n++] = luma(fine(uv + vec2(i, j)*r));
    float x = g[2] + 2.0*g[5] + g[8] - g[0] - 2.0*g[3] - g[6], y = g[6] + 2.0*g[7] + g[8] - g[0] - 2.0*g[1] - g[2];
    float e = clamp(length(vec2(x, y))*amount*4.0, 0.0, 1.0); vec3 paint = paper > .5 ? vec3(.62)*(1.0 - e) + ink*.1*e : .093 + ink*.52*e;
    return mix(paint, paper > .5 ? image(uv)*(1.0 - e) + .093*e : image(uv) + ink*.5*e, over_);
}

====
effect "Emboss" Style
says "As if pressed into paper, with light from one side."
number amount "Depth" 0 3 1
number angle "Light from" -180 180 -135
number size "Size" 0 1 .2
number color_ "Keep the picture" 0 1 0
soft fine = .0004 + size*size*.003
picture {
    float a = radians(angle); vec2 d = vec2(cos(a), sin(a))*(1.0 + size*4.0)*pixel;
    float h = (luma(fine(uv - d)) - luma(fine(uv + d)))*amount*2.5;
    return mix(vec3(.41), image(uv), color_) - h;
}

====
effect "Newspaper" Style
says "Printed dots, large where the picture is dark."
number size "Size of the dots" 0 1 .3
number angle "Turn" 0 90 30
switch color_ "In color" on
soft wide = (.004 + size*size*.03)*.35
code {
    float dots(vec2 p, float turns, float s, int i) {
        vec2 k = vec2(aspect, 1.0), q = turn(p*k, turns)/s, m = floor(q) + .5; vec3 c = wide(turn(m*s, -turns)/k); float v = i < 0 ? luma(c) : c[i];
        float ink = 1.0 - clamp((v - .1)/.55, 0.0, 1.0); return smoothstep(-.12, .12, length(q - m) - sqrt(ink)*.72);
    }
}
picture {
    float s = .004 + size*size*.03, a = angle/360.0;
    if (color_ < .5) return mix(vec3(.093), vec3(.62), dots(uv, a, s, -1));
    return mix(vec3(.093), vec3(.62), vec3(dots(uv, a + .04, s, 0), dots(uv, a + .21, s, 1), dots(uv, a, s, 2)));
}
"""
