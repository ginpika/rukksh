#version 300 es
precision highp float;

uniform vec4 screen; // layout size, drawing buffer size
uniform vec2 source; // download centre x, bottom y
uniform vec3 frame;  // left, top, right of the demo
uniform float clock;
uniform vec3 cursor;
uniform float strandDelay[6];
out vec4 pixel;

const vec3 violet = vec3(.71, .43, 1.);
const vec3 frost = vec3(.46, .72, 1.);
const vec3 pearl = vec3(1., .95, 1.);
// Local bloom at the beam/rim junction. 0 = thin, 1 = original full glow.
const float IMPACT = 0.5;

float randomAt(vec2 cell) {
  vec3 v = fract(cell.xyx * vec3(.1273, .1587, .1327));
  v += dot(v, v.zxy + 31.9);
  return fract((v.x + v.z) * v.y);
}

float fog(vec2 p) {
  vec2 base = floor(p);
  vec2 f = smoothstep(vec2(0.), vec2(1.), fract(p));
  return mix(mix(randomAt(base), randomAt(base + vec2(1,0)), f.x),
             mix(randomAt(base + vec2(0,1)), randomAt(base + 1.), f.x), f.y);
}

float soft(float d, float radius) {
  float r = d / radius;
  return exp2(-r*r);
}

// Each lane runs at its own velocity. Drift is continuous across cell boundaries.
float dust(vec2 p, float speed, float trail) {
  float lane = randomAt(vec2(floor(p.x / 9.), 32.));
  p.y -= speed * (.36 + lane) * clock;
  vec2 grid = p / vec2(9., 19.);
  float id = randomAt(floor(grid));
  vec2 d = (fract(grid) - vec2(.2 + .6 * id, .5)) * vec2(9., 19.);
  return soft(d.x, .42 + .28 * id) * soft(d.y, .65 + trail * lane * lane) *
         (.23 + .77 * id) * (.78 + .22 * sin(4. * clock + id * 17.));
}

// Lower the middle of each strand while keeping both ends anchored.
float strands(float dx, float h, float unit, float elapsed) {
  if (elapsed <= 0.) return 0.;
  float travel = .95 * (155. - h) / (155. - 24.);
  int first = dx < 0. ? 0 : 3;
  float side = sign(dx) * 1.7;
  float start = 239. + 3. * sin(side);
  float bend = smoothstep(35., 93., h) * (1. - smoothstep(93., 150., h));
  float drift = sin(side + clock * .73 + h * .014);
  float glow = 0.;
  for (int i = 0; i < 3; ++i) {
    float reveal = smoothstep(0., .18, elapsed - strandDelay[first + i] - travel);
    if (reveal <= 0.) continue;
    float n = float(i);
    float phase = n * 2.4 + side;
    float sag = bend * (8. + n + 1.6 * sin(clock * 1.1 + h * .025 + phase));
    float t = 1. - (h + sag) / start;
    float sweep = t * t / (1. + 1.65 * (1. - t));
    float gap = 5.2 * smoothstep(.04, .34, sweep);
    float path = 5. + sweep * (99. + 4. * drift) + n * gap;
    float offset = abs(dx) - path;
    float width = (.72 + .09 * cos(phase) + .65 * sweep) / sqrt(unit);
    float shimmer = .16 + .035 * sin(phase + h * .049 + clock * 3.);
    glow += reveal * shimmer * (soft(offset, width) + .24 * soft(offset, width * 3.));
  }
  return glow;
}

// Downstream of the corner, neighbouring ribbons stretch at different speeds.
vec3 curtain(float d, float below, float strength, vec3 tint, float phase) {
  float z = max(0., below);
  float travel = sqrt(z + 40.) * 23.;
  float speed = travel - 170. * clock + phase;
  float swirl = fog(vec2(.03 * d, .009 * speed));
  float offset = d - (3. + .038 * z) * (.6 + swirl);
  float thread = fog(vec2(.35 * offset, .024 * speed));
  float strands = pow(thread, 3.) + .08;
  vec3 light = tint * soft(d, 68.) * (.38 + .36 * swirl);
  light += pearl * soft(offset, 14.) * (.62 + strands) * soft(z, 194.);
  light += mix(frost, vec3(1., .58, .26), swirl) * soft(offset, 19.) * strands * 1.45;
  light += pearl * soft(d, 3.) * (.34 + .6 * swirl);
  light += dust(vec2(d, travel + phase), 197., 3.8) * soft(d, 34.) * pearl;
  return light * strength * soft(z, 294.) * smoothstep(-24., 12., below);
}

void main() {
  vec2 pos = vec2(gl_FragCoord.x, screen.w - gl_FragCoord.y) * screen.xy / screen.zw;
  float unit = clamp(screen.x / 1160., .52, 1.1);
  float edge = max(frame.x - pos.x, pos.x - frame.z);
  if (pos.y > frame.y + 22. && edge < -1.) {
    pixel = vec4(0., 0., 0., 1.);
    return;
  }

  vec2 delta = pos - cursor.xy;
  pos += .19 * cursor.z * delta * soft(length(delta), 84. * unit);
  float h = (frame.y - pos.y) / unit;
  float dx = (pos.x - source.x) / unit;
  float d = abs(dx);
  float high = max(h, 0.);
  float outside = max(edge, 0.) / unit;
  float scale = max(frame.z - frame.x, 1.);
  float reach = abs(pos.x - source.x) / scale;
  float top = (pos.y - source.y) / unit;

  // The leading front crosses the page only on entry. After that, only
  // the advected fields move. Neither resizing nor hovering resets the clock.
  float fall = min(clock / 1.12, 1.);
  float tip = (frame.y + 96.) * fall * fall - 48.;
  float beam = 1. - smoothstep(-45., 45., pos.y - tip);
  float arrived = clock - 1.07;
  const float rimTime = .98;
  const float fallPerPixel = .0027;
  const float runoffFade = .18;
  float spread = smoothstep(-.16, .22, arrived - rimTime * reach - high * .0016);
  float runoff = smoothstep(-.15, runoffFade, arrived - rimTime * reach + min(0., h) * fallPerPixel);

  vec3 light = vec3(0.);
  if (d < 520.) {
    float flow = clock * 108.;
    vec2 drift = vec2(dx, pos.y / unit - flow);
    float mist = fog(drift * .012) * .67 + fog(drift * .026 + 4.) * .33;
    float plume = soft(dx, 154.) * (.1 + .23 * mist) + soft(dx, 53.) * .26;
    float flare = mix(14., 18., IMPACT) * soft(high, mix(47., 88., IMPACT));
    float width = 8.4 + 1.6 * mist + flare + 11. * soft(top, 13.);
    float filament = soft(dx, width) * 1.23 + soft(dx, width * 2.1) * .31;
    vec3 column = violet * plume + pearl * filament;
    column += pearl * soft(dx, 68.) * soft(top, 16.) * .68;
    column += violet * soft(dx, 133.) * soft(top, 64.) * mist * .48;
    float bend = 1. + 3.7 * exp(-high / 51.);
    float lane = d / bend;
    if (high < 155. && d < 128.) {
      // Wait for the longer of the two paths to reach the bottom of the canvas.
      float farCorner = max(source.x - frame.x, frame.z - source.x) / scale;
      float pathTime = rimTime * farCorner + (screen.y - frame.y) / unit * fallPerPixel + runoffFade;
      float bendMask = smoothstep(24., 72., high) * (1. - smoothstep(105., 155., high));
      column += pearl * strands(dx, high, unit, arrived - pathTime) * bendMask;
    }
    column += pearl * dust(vec2(dx / sqrt(bend), pos.y), 91., .45) * soft(lane, 69.) * .88;
    light += column * beam * soft(min(h, 0.), 27.) * soft(outside, 55.);
  }

  // Keep the bright line narrow across the rim, letting the coloured haze taper.
  float taper = 1. - smoothstep(0., .95, reach);
  float contact = IMPACT * soft(d, 99.);
  float ribbon = mix(18. + 12. * taper, 43., contact);
  float ripple = fog(vec2(d * .017 - clock * 3., high * .036));
  vec3 hue = mix(violet, frost, smoothstep(20., 245., -dx));
  vec3 pool = pearl * (soft(h, ribbon) * 1.04 + soft(h, 4.) * .38);
  pool += hue * soft(h, 58. + 72. * taper) * (.38 + .12 * ripple);
  pool += pearl * soft(h, ribbon * 1.85) * .24;
  pool += pearl * soft(h, 104.) * .84 * contact;
  pool += frost * dust(vec2(high, d), 204., 1.3) * soft(high - ribbon, 14.) * .7;
  pool *= spread * soft(outside, 21.);
  // Blend the two light fields without adding their full intensities at impact.
  light = mix(sqrt(light * light + pool * pool), light + pool, contact);

  if (h < 25. && edge > -24. * unit) {
    bool left = pos.x < (frame.x + frame.z) * .5;
    light += curtain(edge / unit, -h, runoff * (left ? .84 : 1.),
                     left ? frost : violet, left ? 97. : 0.);
  }
  pixel = vec4(light, 1.);
}
