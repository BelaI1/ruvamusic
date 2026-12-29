#!/usr/bin/env python3
"""Generate RuvaMusic's bundled demo tracks, cover art and launcher icon.

Everything is synthesized here (sine-based pads, plucks and bass; gradient
cover art) so the app ships with zero copyrighted music or artwork.
Outputs OGG tracks into res/raw, covers into assets/covers and launcher
icons into the mipmap folders. Requires numpy, Pillow and ffmpeg.
"""
import math
import os
import subprocess
import wave

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = os.path.join(ROOT, "app/src/main/res/raw")
COVERS = os.path.join(ROOT, "app/src/main/assets/covers")
RES = os.path.join(ROOT, "app/src/main/res")
SR = 22050

# title, artist, tempo, chord roots (Hz) with chord quality, palette, seed
TRACKS = [
    ("Neon Skyline", "Vector Coast", 104,
     [(110.00, "min"), (87.31, "maj"), (130.81, "maj"), (98.00, "maj")],
     ((24, 8, 64), (190, 24, 120), (255, 122, 61)), 11),
    ("Midnight Espresso", "The Paper Moons", 82,
     [(146.83, "min7"), (98.00, "maj7"), (130.81, "maj7"), (110.00, "min7")],
     ((26, 16, 10), (122, 72, 32), (232, 184, 120)), 23),
    ("Solar Bloom", "Aria Fields", 96,
     [(130.81, "maj"), (164.81, "min"), (174.61, "maj"), (196.00, "maj")],
     ((8, 48, 40), (16, 160, 110), (250, 214, 90)), 37),
    ("Deep Orbit", "Kosmo Relay", 72,
     [(82.41, "min"), (82.41, "min"), (103.83, "maj"), (123.47, "min")],
     ((4, 8, 40), (30, 80, 200), (120, 220, 255)), 53),
]

QUALITIES = {
    "maj": [0, 4, 7, 12],
    "min": [0, 3, 7, 12],
    "maj7": [0, 4, 7, 11],
    "min7": [0, 3, 7, 10],
}


def note(root, semis):
    return root * (2.0 ** (semis / 12.0))


def envelope(n, attack, release):
    env = np.ones(n)
    a = min(n, int(attack * SR))
    r = min(n, int(release * SR))
    if a > 0:
        env[:a] = np.linspace(0.0, 1.0, a) ** 1.5
    if r > 0:
        env[-r:] *= np.linspace(1.0, 0.0, r) ** 1.5
    return env


def synth_track(chords, bpm, seed):
    rng = np.random.default_rng(seed)
    beat = 60.0 / bpm
    bar = beat * 4
    bars = len(chords) * 4  # four passes over the progression
    total = int(bar * bars * SR)
    mix = np.zeros(total)
    t_all = np.arange(total) / SR

    for bar_i in range(bars):
        root, quality = chords[bar_i % len(chords)]
        start = int(bar_i * bar * SR)
        length = int(bar * SR)
        seg = slice(start, min(total, start + length))
        n = seg.stop - seg.start
        t = np.arange(n) / SR

        # Warm pad: chord tones with a slow swell.
        pad = np.zeros(n)
        for semis in QUALITIES[quality]:
            f = note(root, semis + 12)
            pad += np.sin(2 * np.pi * f * t)
            pad += 0.35 * np.sin(2 * np.pi * f * 2 * t + 0.4)
            pad += 0.12 * np.sin(2 * np.pi * f * 3 * t)
        pad /= len(QUALITIES[quality]) * 1.47
        mix[seg] += 0.30 * pad * envelope(n, bar * 0.35, bar * 0.45)

        # Bass on beats 1 and 3.
        for beat_i in (0, 2):
            bs = start + int(beat_i * beat * SR)
            bl = int(beat * 1.8 * SR)
            bt = np.arange(bl) / SR
            bass = np.sin(2 * np.pi * root * bt) + 0.25 * np.sin(4 * np.pi * root * bt)
            end = min(total, bs + bl)
            mix[bs:end] += 0.34 * bass[: end - bs] * envelope(end - bs, 0.01, beat * 1.2)

        # Soft kick on every beat, brushed hat off-beat.
        for beat_i in range(4):
            ks = start + int(beat_i * beat * SR)
            kl = int(0.16 * SR)
            kt = np.arange(kl) / SR
            freq = 110.0 * np.exp(-kt * 18) + 42.0
            kick = np.sin(2 * np.pi * np.cumsum(freq) / SR) * np.exp(-kt * 14)
            end = min(total, ks + kl)
            mix[ks:end] += 0.38 * kick[: end - ks]
            hs = start + int((beat_i + 0.5) * beat * SR)
            hl = int(0.05 * SR)
            hat = rng.standard_normal(hl)
            hat = np.diff(np.concatenate(([0.0], hat)))  # crude high-pass
            end = min(total, hs + hl)
            mix[hs:end] += 0.05 * hat[: end - hs] * np.exp(-np.arange(end - hs) / SR * 90)

        # Arpeggio plucks: pentatonic walk over the chord, eighth notes.
        scale = [12, 15, 19, 24, 27, 31, 24, 19] if quality.startswith("min") \
            else [12, 16, 19, 24, 28, 31, 24, 19]
        for step in range(8):
            if rng.random() < 0.18:
                continue
            semis = scale[(step + bar_i) % len(scale)]
            f = note(root, semis + 12)
            ps = start + int(step * beat * 0.5 * SR)
            pl = int(beat * 0.9 * SR)
            pt = np.arange(pl) / SR
            pluck = np.sin(2 * np.pi * f * pt) + 0.4 * np.sin(4 * np.pi * f * pt)
            pluck *= np.exp(-pt * 5.5)
            end = min(total, ps + pl)
            mix[ps:end] += 0.16 * pluck[: end - ps]

    # Gentle stereo-less master: soft clip + fade in/out for a clean loop.
    mix = np.tanh(mix * 1.15) * 0.82
    fade = int(0.25 * SR)
    mix[:fade] *= np.linspace(0, 1, fade)
    mix[-fade:] *= np.linspace(1, 0, fade)
    return (mix * 32767).astype(np.int16)


def write_ogg(samples, path):
    wav_path = path + ".wav"
    with wave.open(wav_path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(samples.tobytes())
    subprocess.run(
        ["ffmpeg", "-y", "-v", "error", "-i", wav_path,
         "-c:a", "libvorbis", "-q:a", "4", path],
        check=True,
    )
    os.remove(wav_path)


def gradient(size, c1, c2, c3):
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) / size
    d = (x * 0.65 + y * 0.35)
    img = np.zeros((size, size, 3), np.float32)
    for ch in range(3):
        img[..., ch] = np.where(
            d < 0.55,
            c1[ch] + (c2[ch] - c1[ch]) * (d / 0.55),
            c2[ch] + (c3[ch] - c2[ch]) * ((d - 0.55) / 0.45),
        )
    return Image.fromarray(img.clip(0, 255).astype(np.uint8), "RGB")


def make_cover(palette, seed, path):
    size = 512
    rng = np.random.default_rng(seed)
    img = gradient(size, *palette).convert("RGBA")
    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    for _ in range(7):
        cx, cy = rng.uniform(0, size, 2)
        r = rng.uniform(60, 210)
        col = palette[int(rng.integers(1, 3))]
        gd.ellipse([cx - r, cy - r, cx + r, cy + r], fill=col + (70,))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(46)))

    draw = ImageDraw.Draw(img, "RGBA")
    # Sound-wave bars across the lower third, like a frozen equalizer.
    bars = 26
    base_y = size * 0.72
    for i in range(bars):
        x = size * 0.10 + i * (size * 0.80 / (bars - 1))
        h = (0.25 + 0.75 * abs(math.sin(i * 1.35 + seed))) * size * 0.20
        w = size * 0.016
        draw.rounded_rectangle(
            [x - w / 2, base_y - h / 2, x + w / 2, base_y + h / 2],
            radius=w / 2, fill=(255, 255, 255, 225))
    # One bright orb, upper right.
    draw.ellipse([size * 0.66, size * 0.10, size * 0.86, size * 0.30],
                 fill=(255, 255, 255, 235))
    img.convert("RGB").save(path, "PNG", optimize=True)


def make_icon():
    size = 512
    img = Image.new("RGBA", (size, size), (0, 0, 0, 255))
    draw = ImageDraw.Draw(img, "RGBA")
    # Dark surface disc so the black capsule reads on any wallpaper.
    draw.ellipse([8, 8, size - 8, size - 8], fill=(28, 28, 30, 255))
    draw.ellipse([8, 8, size - 8, size - 8], outline=(255, 255, 255, 28), width=3)
    # The capsule.
    cap = [size * 0.13, size * 0.385, size * 0.87, size * 0.615]
    draw.rounded_rectangle(cap, radius=(cap[3] - cap[1]) / 2, fill=(0, 0, 0, 255),
                           outline=(255, 255, 255, 46), width=3)
    # Mini cover dot + waveform inside.
    d = size * 0.115
    cx, cy = size * 0.255, size * 0.5
    draw.rounded_rectangle([cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2],
                           radius=d * 0.28, fill=(255, 94, 58, 255))
    heights = [0.35, 0.7, 1.0, 0.55, 0.85, 0.4]
    for i, h in enumerate(heights):
        x = size * 0.47 + i * size * 0.062
        bh = h * size * 0.13
        w = size * 0.026
        draw.rounded_rectangle([x - w / 2, cy - bh / 2, x + w / 2, cy + bh / 2],
                               radius=w / 2, fill=(255, 255, 255, 255))
    sizes = {"mipmap-mdpi": 48, "mipmap-hdpi": 72, "mipmap-xhdpi": 96,
             "mipmap-xxhdpi": 144, "mipmap-xxxhdpi": 192}
    for folder, px in sizes.items():
        img.resize((px, px), Image.LANCZOS).save(
            os.path.join(RES, folder, "ic_launcher.png"), "PNG", optimize=True)
        img.resize((px, px), Image.LANCZOS).save(
            os.path.join(RES, folder, "ic_launcher_round.png"), "PNG", optimize=True)
    # Adaptive-icon foreground (transparent around the capsule).
    fg = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
    fg.alpha_composite(img.resize((432, 432), Image.LANCZOS))
    fg.save(os.path.join(RES, "drawable", "ic_launcher_foreground.png"),
            "PNG", optimize=True)


def main():
    os.makedirs(RAW, exist_ok=True)
    os.makedirs(COVERS, exist_ok=True)
    for i, (title, artist, bpm, chords, palette, seed) in enumerate(TRACKS, 1):
        samples = synth_track(chords, bpm, seed)
        ogg = os.path.join(RAW, f"track{i}.ogg")
        write_ogg(samples, ogg)
        make_cover(palette, seed, os.path.join(COVERS, f"cover{i}.png"))
        print(f"track{i}: {title} — {artist}, {len(samples)/SR:.1f}s, "
              f"{os.path.getsize(ogg)//1024} KiB")
    make_icon()
    print("icon done")


if __name__ == "__main__":
    main()
