//! RuvaMusic core.
//!
//! Everything that decides *what* the player does lives here, in Rust:
//! playlist state (current track, next/previous, shuffle, repeat), the
//! animated waveform heights, progress math, time formatting, the accent
//! color derived from artwork, and the spring easing used by the island
//! expansion. The Android shell only draws pixels and plays audio.

use std::ffi::c_void;
use std::sync::Mutex;

struct PlayerState {
    count: i32,
    current: i32,
    shuffle: bool,
    repeat: i32, // 0 = off, 1 = repeat all, 2 = repeat one
    rng: u64,
    /// Next track planned ahead of time: a Smart Shuffle pick
    /// (v0.7.0, so Automix can prepare a beat-matched transition
    /// even in shuffle) or a manually queued song (v0.26.0 Play
    /// Next / Add to Queue, which must beat shuffle and the plain
    /// queue order alike). -1 = nothing planned. Set by the shell
    /// (which knows BPM/key and the manual queue), consumed by
    /// next_track / peek_next.
    planned: i32,
    /// Positions already played in the current shuffle cycle; the
    /// fallback pick avoids them until the cycle is exhausted.
    played: Vec<bool>,
}

static STATE: Mutex<PlayerState> = Mutex::new(PlayerState {
    count: 0,
    current: 0,
    shuffle: false,
    repeat: 0,
    rng: 0x9E37_79B9_7F4A_7C15,
    planned: -1,
    played: Vec::new(),
});

fn mark_played(s: &mut PlayerState, index: i32) {
    if s.played.len() != s.count.max(0) as usize {
        s.played.resize(s.count.max(0) as usize, false);
    }
    if index >= 0 && (index as usize) < s.played.len() {
        s.played[index as usize] = true;
    }
}

/// Random shuffle pick that avoids the current track and everything
/// already played this cycle; when the cycle is exhausted it resets
/// (keeping only the outgoing track marked) and picks fresh.
fn shuffle_pick(s: &mut PlayerState) -> i32 {
    if s.played.len() != s.count.max(0) as usize {
        s.played.resize(s.count.max(0) as usize, false);
    }
    mark_played(s, s.current);
    let mut fresh: Vec<i32> = (0..s.count)
        .filter(|&i| i != s.current && !s.played[i as usize])
        .collect();
    if fresh.is_empty() {
        for flag in s.played.iter_mut() {
            *flag = false;
        }
        mark_played(s, s.current);
        fresh = (0..s.count).filter(|&i| i != s.current).collect();
    }
    let pick = fresh[(next_rand(s) % fresh.len() as u64) as usize];
    mark_played(s, pick);
    pick
}

fn with_state<R>(f: impl FnOnce(&mut PlayerState) -> R) -> R {
    let mut guard = STATE.lock().unwrap_or_else(|e| e.into_inner());
    f(&mut guard)
}

/// xorshift64* — tiny deterministic RNG for shuffle, seeded once and
/// advanced on every pick so consecutive shuffles differ.
fn next_rand(state: &mut PlayerState) -> u64 {
    let mut x = state.rng;
    if x == 0 {
        x = 0x2545_F491_4F6C_DD1D;
    }
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    state.rng = x;
    x.wrapping_mul(0x2545_F491_4F6C_DD1D)
}

pub fn set_playlist_size(count: i32) {
    with_state(|s| {
        s.count = count.max(0);
        if s.current >= s.count {
            s.current = (s.count - 1).max(0);
        }
        if s.planned >= s.count || s.planned == s.current {
            s.planned = -1;
        }
        s.played.resize(s.count as usize, false);
    });
}

pub fn set_current(index: i32) -> i32 {
    with_state(|s| {
        if s.count > 0 {
            s.current = index.clamp(0, s.count - 1);
            mark_played(s, s.current);
            if s.planned == s.current {
                s.planned = -1;
            }
        }
        s.current
    })
}

/// Plan the next track ahead of time (Smart Shuffle pick or a
/// manually queued song). Only a valid position different from the
/// current track is accepted; anything else clears the plan.
/// Returns the stored plan.
pub fn set_planned_next(index: i32) -> i32 {
    with_state(|s| {
        s.planned = if index >= 0 && index < s.count && index != s.current {
            index
        } else {
            -1
        };
        s.planned
    })
}

pub fn planned_next() -> i32 {
    with_state(|s| {
        if s.planned >= 0 && s.planned < s.count && s.planned != s.current {
            s.planned
        } else {
            -1
        }
    })
}

pub fn current() -> i32 {
    with_state(|s| s.current)
}

/// Advance to the next track. `auto` is true when the previous track ended
/// by itself; manual skips always wrap around, automatic advance stops at
/// the end of the playlist when repeat is off (returns -1).
pub fn next_track(auto: bool) -> i32 {
    with_state(|s| {
        if s.count <= 0 {
            return -1;
        }
        if auto && s.repeat == 2 {
            // Repeat-one wins on auto-advance, even over a manually
            // queued song (v0.26.0, deliberate): the plan is kept
            // and plays once repeat-one is off or on a manual skip.
            return s.current;
        }
        if s.planned >= 0 && s.planned < s.count && s.planned != s.current {
            // The planned track wins in shuffle AND in plain order:
            // a Smart Shuffle pick (so the transition Automix
            // prepared is the one that actually plays) or a manually
            // queued song (Play Next / Add to Queue priority, which
            // must hold even when context tracks sit between the
            // current song and the manual block after Previous/jump).
            let planned = s.planned;
            s.planned = -1;
            mark_played(s, planned);
            s.current = planned;
            return s.current;
        }
        s.planned = -1;
        if s.shuffle && s.count > 1 {
            s.current = shuffle_pick(s);
            return s.current;
        }
        if s.current + 1 >= s.count {
            if auto && s.repeat == 0 {
                return -1;
            }
            s.current = 0;
        } else {
            s.current += 1;
        }
        s.current
    })
}

pub fn prev_track() -> i32 {
    with_state(|s| {
        if s.count <= 0 {
            return -1;
        }
        if s.shuffle && s.count > 1 {
            s.planned = -1;
            s.current = shuffle_pick(s);
            return s.current;
        }
        s.current = if s.current <= 0 {
            s.count - 1
        } else {
            s.current - 1
        };
        s.current
    })
}

pub fn toggle_shuffle() -> bool {
    with_state(|s| {
        s.shuffle = !s.shuffle;
        // Either direction invalidates any plan; turning shuffle on
        // starts a fresh freshness cycle from the current track.
        s.planned = -1;
        if s.shuffle {
            s.played = vec![false; s.count.max(0) as usize];
            mark_played(s, s.current);
        }
        s.shuffle
    })
}

pub fn shuffle_on() -> bool {
    with_state(|s| s.shuffle)
}

/// Cycles repeat: off -> all -> one -> off. Returns the new mode.
pub fn cycle_repeat() -> i32 {
    with_state(|s| {
        s.repeat = (s.repeat + 1) % 3;
        s.repeat
    })
}

pub fn repeat_mode() -> i32 {
    with_state(|s| s.repeat)
}

/// What `next_track(auto)` would return, without changing any state
/// (the shuffle RNG is not advanced either). Repeat-one on auto-advance
/// returns the current track; a planned track (Smart Shuffle pick or
/// manually queued song) is returned in shuffle and plain order alike
/// (so Automix / crossfade / gapless can prepare it); shuffle with no
/// plan returns -1 until the shell plans one; the end of the list
/// with repeat off returns -1 on auto-advance; repeat-all (and manual
/// skips) wrap.
pub fn peek_next(auto: bool) -> i32 {
    with_state(|s| {
        if s.count <= 0 {
            return -1;
        }
        if auto && s.repeat == 2 {
            return s.current;
        }
        if s.planned >= 0 && s.planned < s.count && s.planned != s.current {
            return s.planned;
        }
        if s.shuffle && s.count > 1 {
            return -1;
        }
        if s.current + 1 >= s.count {
            if auto && s.repeat == 0 {
                -1
            } else {
                0
            }
        } else {
            s.current + 1
        }
    })
}

/// Equal-power crossfade gain for fade progress `t` (0..=1): the
/// incoming track follows sin, the outgoing follows cos, so the sum of
/// squared gains stays ~1 and loudness does not dip mid-fade.
pub fn crossfade_gain(t: f32, incoming: bool) -> f32 {
    crossfade_gain_style(t, incoming, 0)
}

/// Crossfade gain for fade progress `t` (0..=1) in one of three mix
/// styles. Incoming always rises 0 -> 1 and outgoing falls 1 -> 0;
/// only the shape differs:
///
/// * 0, smooth: equal-power sin/cos (see `crossfade_gain`).
/// * 1, linear: incoming `t`, outgoing `1 - t` (constant sum, slight
///   loudness dip in the middle).
/// * 2, sharp: both gains move fast at the start and settle slowly —
///   incoming `1 - (1 - t)^2`, outgoing `(1 - t)^2` — so the new track
///   takes over early in the fade window.
///
/// Unknown styles fall back to smooth (0). `t` is clamped to 0..=1.
pub fn crossfade_gain_style(t: f32, incoming: bool, style: i32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    // The final clamp keeps cos(pi/2)'s tiny negative f32 residue out
    // of the volume the shell applies.
    let gain = match style {
        1 => {
            if incoming {
                t
            } else {
                1.0 - t
            }
        }
        2 => {
            let rest = 1.0 - t;
            if incoming {
                1.0 - rest * rest
            } else {
                rest * rest
            }
        }
        _ => {
            let angle = t * std::f32::consts::FRAC_PI_2;
            if incoming {
                angle.sin()
            } else {
                angle.cos()
            }
        }
    };
    gain.clamp(0.0, 1.0)
}

/// EQ preset band levels in millibels. Presets, in UI order:
/// Flat, Bass Boost, Treble, Vocal, Rock, Pop, Jazz, Classical,
/// Electronic. Bands are the usual 5: ~60Hz, 230Hz, 910Hz, 3.6kHz,
/// 14kHz. Out-of-range preset or band returns 0.
pub fn eq_preset_band(preset: i32, band: i32) -> i32 {
    const PRESETS: [[i32; 5]; 9] = [
        [0, 0, 0, 0, 0],          // Flat
        [900, 600, 200, 0, 0],    // Bass Boost
        [0, 0, 200, 600, 900],    // Treble
        [-200, 100, 600, 500, 100], // Vocal
        [700, 300, -100, 300, 700], // Rock
        [-100, 300, 500, 300, -100], // Pop
        [500, 300, 100, 300, 500], // Jazz
        [500, 200, -100, 200, 500], // Classical
        [900, 500, 0, 400, 800],  // Electronic
    ];
    if !(0..9).contains(&preset) || !(0..5).contains(&band) {
        return 0;
    }
    PRESETS[preset as usize][band as usize]
}

/// Height (0.0..=1.0) of one waveform bar. A sum of incommensurate sines
/// plus a hashed step gives an organic, music-like bounce that is smooth
/// in time and different per bar and per track seed. When paused the bars
/// settle to a low, still line.
pub fn bar_height(bar: i32, time_ms: i64, playing: bool, seed: i32) -> f32 {
    let i = bar.max(0) as f32;
    let seed_f = (seed.unsigned_abs() % 997) as f32;
    if !playing {
        let rest = 0.16 + 0.05 * ((i * 1.7 + seed_f).sin() * 0.5 + 0.5);
        return rest.clamp(0.08, 1.0);
    }
    let t = time_ms.max(0) as f32 / 1000.0;
    let a = (t * 5.1 + i * 1.35 + seed_f * 0.37).sin();
    let b = (t * 8.7 + i * 2.9 + seed_f * 1.13).sin();
    let c = (t * 13.3 + i * 5.7).sin();
    // Beat pulse roughly twice a second, shared by all bars.
    let beat = ((t * 2.0) % 1.0).powf(0.5);
    let pulse = 1.0 - beat * 0.55;
    let v = 0.52 + 0.26 * a + 0.15 * b + 0.07 * c;
    (v * pulse + 0.18).clamp(0.10, 1.0)
}

/// Progress in permille (0..=1000), safe for unknown durations.
pub fn progress_permille(position_ms: i64, duration_ms: i64) -> i32 {
    if duration_ms <= 0 || position_ms <= 0 {
        return 0;
    }
    ((position_ms as f64 / duration_ms as f64) * 1000.0)
        .round()
        .clamp(0.0, 1000.0) as i32
}

/// "0:07", "3:45", "1:02:09" — Apple-style elapsed time.
pub fn format_time(ms: i64) -> String {
    let total = (ms.max(0) / 1000) as u64;
    let (h, m, s) = (total / 3600, (total % 3600) / 60, total % 60);
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

/// "-2:31" remaining time.
pub fn format_remaining(position_ms: i64, duration_ms: i64) -> String {
    if duration_ms <= 0 {
        return "-0:00".to_string();
    }
    format!("-{}", format_time((duration_ms - position_ms).max(0)))
}

/// Turn the average artwork color into a tasteful accent: keep the hue,
/// lift saturation and lightness into a range that glows on pure black
/// without turning neon. Returns an ARGB int.
pub fn accent_color(r: i32, g: i32, b: i32) -> i32 {
    let (r, g, b) = (
        r.clamp(0, 255) as f32 / 255.0,
        g.clamp(0, 255) as f32 / 255.0,
        b.clamp(0, 255) as f32 / 255.0,
    );
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let delta = max - min;
    let mut h = if delta < f32::EPSILON {
        0.58 // neutral artwork: fall back to a calm blue
    } else if max == r {
        ((g - b) / delta) % 6.0
    } else if max == g {
        (b - r) / delta + 2.0
    } else {
        (r - g) / delta + 4.0
    };
    h /= 6.0;
    if h < 0.0 {
        h += 1.0;
    }
    let l_in = (max + min) / 2.0;
    let s_in = if delta < f32::EPSILON {
        0.0
    } else {
        delta / (1.0 - (2.0 * l_in - 1.0).abs()).max(f32::EPSILON)
    };
    let s = s_in.clamp(0.55, 0.92);
    let l: f32 = 0.62;
    let c = (1.0 - (2.0 * l - 1.0).abs()) * s;
    let x = c * (1.0 - ((h * 6.0) % 2.0 - 1.0).abs());
    let m = l - c / 2.0;
    let (rr, gg, bb) = match (h * 6.0) as i32 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    let to_byte = |v: f32| ((v + m) * 255.0).round().clamp(0.0, 255.0) as i32;
    (0xFF << 24) | (to_byte(rr) << 16) | (to_byte(gg) << 8) | to_byte(bb)
}

/// Damped spring easing for the island expansion: fast start, a whisper
/// of overshoot, then settle. Input and output are 0..=1 (output may
/// exceed 1 slightly mid-flight, which is the point).
pub fn ease_spring(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    if t >= 1.0 {
        return 1.0;
    }
    1.0 - (-6.0 * t).exp() * ((10.0 * t).cos() + 0.6 * (10.0 * t).sin())
}

// -----------------------------------------------------------------------------
// Automix engine (v0.4.0): track analysis (tempo, beat phase, key/Camelot,
// energy, intro/outro, waveform peaks), compatibility scoring, transition
// planning, mix curves and smart ordering. Pure Rust, no external crates.
// The Android shell decodes audio to mono PCM (expected 11025 Hz) and
// applies the gains this engine computes.
// -----------------------------------------------------------------------------

/// NaN/infinity from the shell becomes 0 instead of poisoning the math.
fn sane(x: f32) -> f32 {
    if x.is_finite() {
        x
    } else {
        0.0
    }
}

fn clamp01(x: f32) -> f32 {
    sane(x).clamp(0.0, 1.0)
}

/// Camelot wheel position for a tonic (0 = C .. 11 = B) and mode
/// (1 = major, 0 = minor). Returns (number 1..=12, letter 0 = A minor,
/// 1 = B major). Tables are indexed by tonic:
/// major C=8B G=9B D=10B A=11B E=12B B=1B F#=2B Db=3B Ab=4B Eb=5B Bb=6B
/// F=7B; minor A=8A E=9A B=10A F#=11A C#=12A G#=1A D#=2A A#=3A F=4A C=5A
/// G=6A D=7A.
fn camelot_for(tonic: i32, mode: i32) -> (i32, i32) {
    const MAJOR: [i32; 12] = [8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1];
    const MINOR: [i32; 12] = [5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10];
    if !(0..12).contains(&tonic) {
        return (0, 0);
    }
    if mode == 1 {
        (MAJOR[tonic as usize], 1)
    } else {
        (MINOR[tonic as usize], 0)
    }
}

/// Key-compatibility score 0..=100 from two Camelot positions. Same code
/// is perfect; the relative major/minor (same number, other letter) and
/// the neighbours on the wheel (±1, same letter) mix cleanly; anything
/// farther falls off fast. Unknown keys (number outside 1..=12) are
/// neutral rather than punishing.
fn camelot_score(num_a: i32, letter_a: i32, num_b: i32, letter_b: i32) -> f32 {
    if !(1..=12).contains(&num_a) || !(1..=12).contains(&num_b) {
        return 50.0;
    }
    let raw = (num_a - num_b).abs();
    let dist = raw.min(12 - raw);
    let same_letter = letter_a == letter_b;
    match (dist, same_letter) {
        (0, true) => 100.0,
        (0, false) => 90.0,  // relative major/minor
        (1, true) => 85.0,   // one step on the wheel
        (1, false) => 55.0,  // diagonal
        (2, true) => 45.0,
        (2, false) => 35.0,
        (3, true) => 25.0,
        (3, false) => 18.0,
        (_, true) => 12.0,
        (_, false) => 6.0,
    }
}

/// Tempo difference in percent, folding half/double time so 70 vs 140 BPM
/// counts as (nearly) matching instead of 100% apart.
fn bpm_diff_percent(bpm_a: f32, bpm_b: f32) -> f32 {
    let mut ratio = bpm_b / bpm_a;
    while ratio > std::f32::consts::SQRT_2 {
        ratio /= 2.0;
    }
    while ratio < std::f32::consts::FRAC_1_SQRT_2 {
        ratio *= 2.0;
    }
    (ratio.max(1.0 / ratio) - 1.0) * 100.0
}

/// How well two tracks mix, 0..=100; -1 when either bpm is missing.

/// Evaluate a user-drawn curve: `points` are y values (0..1) at evenly
/// spaced x positions across the transition. Smoothstep interpolation
/// between neighbours so dragged points make musical curves, and the
/// endpoints are honored exactly.
pub fn automix_custom_curve(points: &[f32], t: f32) -> f32 {
    if points.is_empty() {
        return clamp01(t);
    }
    if points.len() == 1 {
        return clamp01(sane(points[0]));
    }
    let x = clamp01(t) * (points.len() - 1) as f32;
    let i = (x.floor() as usize).min(points.len() - 2);
    let f = x - i as f32;
    let smooth = f * f * (3.0 - 2.0 * f);
    let a = clamp01(sane(points[i]));
    let b = clamp01(sane(points[i + 1]));
    clamp01(a + (b - a) * smooth)
}

/// Weights: tempo 40%, Camelot key 45%, energy distance 15%.
pub fn automix_compat(
    bpm_a: f32,
    cam_num_a: i32,
    cam_letter_a: i32,
    energy_a: f32,
    bpm_b: f32,
    cam_num_b: i32,
    cam_letter_b: i32,
    energy_b: f32,
) -> f32 {
    let (bpm_a, bpm_b) = (sane(bpm_a), sane(bpm_b));
    if bpm_a <= 0.0 || bpm_b <= 0.0 {
        return -1.0;
    }
    let bpm_score = (100.0 - 6.0 * bpm_diff_percent(bpm_a, bpm_b)).clamp(0.0, 100.0);
    let key_score = camelot_score(cam_num_a, cam_letter_a, cam_num_b, cam_letter_b);
    let energy_score =
        (100.0 - (clamp01(energy_a) - clamp01(energy_b)).abs() * 120.0).clamp(0.0, 100.0);
    (0.40 * bpm_score + 0.45 * key_score + 0.15 * energy_score).clamp(0.0, 100.0)
}

/// One channel of a mix preset at progress `t` (0..=1).
/// Presets: 1 = Fade, 2 = Rise, 3 = BassSwap, 4 = EchoOut,
/// 6 = Blend, 7 = FilterSweep, 8 = DropCut (5 = Custom is drawn by
/// the user in Java; 0/Auto and unknown values behave as Fade, and
/// the planner resolves Auto to a concrete preset before playback).
/// Channels: 0 = volOut,
/// 1 = volIn, 2 = bassOut, 3 = bassIn (bass values are gain coefficients
/// 0..=1 applied to the low band), 4 = effectAmount 0..=1.
/// `intensity` blends the preset curve with the neutral shape: linear
/// for volumes, 1.0 (untouched) for bass, 0 for the effect.
pub fn automix_mix_curve(preset: i32, t: f32, channel: i32, intensity: f32) -> f32 {
    let t = clamp01(t);
    let intensity = clamp01(intensity);
    let angle = t * std::f32::consts::FRAC_PI_2;
    // (volOut, volIn, bassOut, bassIn, effect)
    let curve: (f32, f32, f32, f32, f32) = match preset {
        2 => {
            // Rise: the incoming track takes over early while a riser
            // effect swells and then releases.
            let a = t.powf(0.7) * std::f32::consts::FRAC_PI_2;
            (
                a.cos(),
                a.sin(),
                1.0 - t,
                (t * 1.5).min(1.0),
                (std::f32::consts::PI * t).sin(),
            )
        }
        3 => {
            // BassSwap: equal-power volumes, but the outgoing bass is
            // cut across the first half and the incoming bass only
            // enters across the second, so the low end never doubles.
            let out_cut = (t * 2.0).min(1.0);
            let in_cut = ((t - 0.5) * 2.0).max(0.0);
            (
                angle.cos(),
                angle.sin(),
                0.5 * (1.0 + (std::f32::consts::PI * out_cut).cos()),
                0.5 * (1.0 - (std::f32::consts::PI * in_cut).cos()),
                0.3 * (std::f32::consts::PI * t).sin(),
            )
        }
        4 => {
            // EchoOut: the outgoing track falls away exponentially
            // into an echo tail (effect high at the end) while the
            // incoming track waits, then rises.
            let decay = (-3.0 * t).exp();
            let vol_out = (decay - (-3.0f32).exp()) / (1.0 - (-3.0f32).exp());
            let a = t.powf(1.3) * std::f32::consts::FRAC_PI_2;
            (
                vol_out,
                a.sin(),
                1.0 - t,
                t.sqrt(),
                t.powf(1.5),
            )
        }
        6 => {
            // Blend: a long harmonic blend. Equal-power volumes ride
            // a slower smoothstep S-curve so both songs share the
            // middle, the bass trades places gently (outgoing eases
            // to 0.35 instead of vanishing, incoming starts there)
            // and the effect stays a light wash.
            let s = t * t * (3.0 - 2.0 * t);
            let a = s * std::f32::consts::FRAC_PI_2;
            (
                a.cos(),
                a.sin(),
                1.0 - 0.65 * s,
                0.35 + 0.65 * s,
                0.18 * (std::f32::consts::PI * t).sin(),
            )
        }
        7 => {
            // FilterSweep: the outgoing track thins out like a DJ
            // filter closing — its bass drains steadily while the
            // volume holds, then falls late. The incoming track
            // enters almost bass-less and its bass only opens after
            // ~55%; the effect swells to a peak around 75% and then
            // settles as the new track takes over.
            let s = t * t * (3.0 - 2.0 * t);
            let late = ((t - 0.55) / 0.45).clamp(0.0, 1.0);
            let late_s = late * late * (3.0 - 2.0 * late);
            let enter = (t / 0.85).clamp(0.0, 1.0);
            let enter_s = enter * enter * (3.0 - 2.0 * enter);
            let d = (t - 0.75) / 0.28;
            (
                (1.0 - 0.15 * t) * (1.0 - late_s),
                (enter_s * std::f32::consts::FRAC_PI_2).sin(),
                1.0 - 0.85 * s,
                0.05 + 0.95 * late_s,
                0.9 * (-d * d).exp(),
            )
        }
        8 => {
            // DropCut: the outgoing track plays at full power until
            // ~82% under a light build effect, then a hard cut (a
            // 3%-wide ramp so it does not click) drops the incoming
            // track in at full power, bass swapping at the cut.
            let cut = 0.82;
            let x = ((t - (cut - 0.015)) / 0.03).clamp(0.0, 1.0);
            let x_s = x * x * (3.0 - 2.0 * x);
            let effect = if t < cut {
                let u = t / cut;
                0.4 * u * u * (3.0 - 2.0 * u)
            } else {
                0.4 * (1.0 - (t - cut) / (1.0 - cut))
            };
            (1.0 - x_s, x_s, 1.0 - x_s, x_s, effect)
        }
        _ => {
            // Fade: plain equal-power crossfade, bass untouched.
            (angle.cos(), angle.sin(), 1.0, 1.0, 0.0)
        }
    };
    let (value, neutral) = match channel {
        0 => (curve.0, 1.0 - t),
        1 => (curve.1, t),
        2 => (curve.2, 1.0),
        3 => (curve.3, 1.0),
        4 => (curve.4, 0.0),
        _ => return 0.0,
    };
    clamp01(neutral + intensity * (value - neutral))
}

/// Order tracks for a smooth set: start at `start_index`, then greedily
/// pick the remaining analyzed track most compatible with the previous
/// one. `features` holds 4 values per track:
/// [bpm, camelotNumber, camelotLetter, energy]. Unanalyzed tracks
/// (bpm <= 0) go last in their original order.
pub fn automix_smart_order(features: &[f32], start_index: i32) -> Vec<i32> {
    let count = features.len() / 4;
    if count == 0 {
        return Vec::new();
    }
    let feat = |i: usize| -> (f32, i32, i32, f32) {
        (
            sane(features[i * 4]),
            sane(features[i * 4 + 1]) as i32,
            sane(features[i * 4 + 2]) as i32,
            sane(features[i * 4 + 3]),
        )
    };
    let start = if (0..count as i32).contains(&start_index) {
        start_index as usize
    } else {
        0
    };
    let mut remaining: Vec<usize> = (0..count).filter(|&i| i != start).collect();
    let mut order: Vec<i32> = vec![start as i32];
    let mut current = start;
    loop {
        // Best analyzed candidate against the current track. When the
        // current track itself is unanalyzed every score is -1 and the
        // first analyzed track in original order wins the tie.
        let (cb, cn, cl, ce) = feat(current);
        let mut best: Option<usize> = None;
        let mut best_score = f32::MIN;
        for &cand in &remaining {
            let (b, n, l, e) = feat(cand);
            if b <= 0.0 {
                continue;
            }
            let score = automix_compat(cb, cn, cl, ce, b, n, l, e);
            if score > best_score {
                best_score = score;
                best = Some(cand);
            }
        }
        match best {
            Some(next) => {
                remaining.retain(|&i| i != next);
                order.push(next as i32);
                current = next;
            }
            None => break,
        }
    }
    // Whatever is left is unanalyzed: keep its original order.
    for i in remaining {
        order.push(i as i32);
    }
    order
}

/// Average transition compatibility of an ordering, 0..100, or -1
/// when fewer than two tracks are ordered. A pair with a missing
/// analysis counts as a neutral 45 (the same neutral score Smart
/// Shuffle uses), so unanalyzed tracks neither inflate nor sink the
/// average and are never dropped from the playlist.
pub fn mixed_playlist_average(features: &[f32], order: &[i32]) -> f32 {
    let count = features.len() / 4;
    if count < 2 || order.len() < 2 {
        return -1.0;
    }
    let feat = |i: usize| -> (f32, i32, i32, f32) {
        (
            sane(features[i * 4]),
            sane(features[i * 4 + 1]) as i32,
            sane(features[i * 4 + 2]) as i32,
            sane(features[i * 4 + 3]),
        )
    };
    let mut total = 0.0f32;
    let mut pairs = 0usize;
    for w in order.windows(2) {
        let (a, b) = (w[0], w[1]);
        if a < 0 || b < 0 || a as usize >= count || b as usize >= count {
            continue;
        }
        let (ba, na, la, ea) = feat(a as usize);
        let (bb, nb, lb, eb) = feat(b as usize);
        let compat = automix_compat(ba, na, la, ea, bb, nb, lb, eb);
        total += if compat < 0.0 { 45.0 } else { compat };
        pairs += 1;
    }
    if pairs == 0 {
        -1.0
    } else {
        (total / pairs as f32).clamp(0.0, 100.0)
    }
}

/// Smart Reorder for a Mixed Playlist: keep `start_index` first, then
/// order the rest to maximise the average compatibility of consecutive
/// transitions. Unlike the queue Smart Order this keeps unanalyzed
/// tracks in play with a neutral pair score instead of pushing them
/// all to the end, and each pick looks one step ahead (the best
/// follow-up transition counts for 35%) so a locally-best pick that
/// strands the next transition loses to a smoother path. A tiny bonus
/// keeps an already-adjacent pair together on ties, so a playlist that
/// already flows barely moves. Lookahead is skipped for very long
/// playlists to stay instant on the UI thread.
pub fn mixed_playlist_order(features: &[f32], start_index: i32) -> Vec<i32> {
    let count = features.len() / 4;
    if count == 0 {
        return Vec::new();
    }
    let feat = |i: usize| -> (f32, i32, i32, f32) {
        (
            sane(features[i * 4]),
            sane(features[i * 4 + 1]) as i32,
            sane(features[i * 4 + 2]) as i32,
            sane(features[i * 4 + 3]),
        )
    };
    let pair = |a: usize, b: usize| -> f32 {
        let (ba, na, la, ea) = feat(a);
        let (bb, nb, lb, eb) = feat(b);
        let compat = automix_compat(ba, na, la, ea, bb, nb, lb, eb);
        if compat < 0.0 { 45.0 } else { compat }
    };
    let start = if (0..count as i32).contains(&start_index) {
        start_index as usize
    } else {
        0
    };
    let mut remaining: Vec<usize> = (0..count).filter(|&i| i != start).collect();
    let mut order: Vec<i32> = vec![start as i32];
    let mut current = start;
    while !remaining.is_empty() {
        let lookahead = remaining.len() <= 80;
        let mut best_pos = 0usize;
        let mut best_score = f32::MIN;
        for (pos, &cand) in remaining.iter().enumerate() {
            let mut score = pair(current, cand);
            if lookahead && remaining.len() > 1 {
                let mut follow = f32::MIN;
                for &next in &remaining {
                    if next != cand {
                        follow = follow.max(pair(cand, next));
                    }
                }
                if follow > f32::MIN {
                    score += 0.35 * follow;
                }
            }
            if cand == current + 1 {
                score += 1.5;
            }
            if score > best_score {
                best_score = score;
                best_pos = pos;
            }
        }
        current = remaining.remove(best_pos);
        order.push(current as i32);
    }
    order
}

/// Manual reorder (v0.17.0): target index when moving the item at
/// `from` one step in `delta`'s direction inside a list of `len`,
/// or -1 when the move is impossible (too short, out of range, no
/// direction, or already at the edge). One step per tap keeps the
/// order predictable and every intermediate order saved.
pub fn reorder_target(len: i32, from: i32, delta: i32) -> i32 {
    if len < 2 || from < 0 || from >= len || delta == 0 {
        return -1;
    }
    let target = from + delta.signum();
    if target < 0 || target >= len {
        -1
    } else {
        target
    }
}

/// Pinned-item key kind (v0.20.0, folders v0.21.0): keys are
/// "song:<id>", "playlist:<name>", "album:<name>", "artist:<name>"
/// or "folder:<name>". Returns 1 song, 2 playlist, 3 album,
/// 4 artist, 5 folder, or 0 for anything else
/// (unknown prefix, missing colon, empty id/name). The name itself
/// may contain colons; only the first one splits.
pub fn pinned_key_kind(key: &str) -> i32 {
    let Some((prefix, rest)) = key.split_once(':') else {
        return 0;
    };
    if rest.trim().is_empty() {
        return 0;
    }
    match prefix {
        "song" => 1,
        "playlist" => 2,
        "album" => 3,
        "artist" => 4,
        "folder" => 5,
        _ => 0,
    }
}

/// Home-screen widget layout tier for a size in dp (v0.18.0):
/// 0 = compact (narrow: cover, title, play), 1 = standard capsule
/// (full controls), 2 = large (capsule + Made for You mixes).
/// Unknown sizes (0, as some launchers report before the first
/// layout) fall back to the standard capsule, never compact.
pub fn widget_layout_tier(min_width_dp: i32, min_height_dp: i32) -> i32 {
    if min_width_dp > 0 && min_width_dp < 250 {
        0
    } else if min_height_dp >= 170 {
        2
    } else {
        1
    }
}

/// Wake-up alarm fade-in gain for progress t (0..1): a smoothstep
/// that starts near silence, rises gently through the middle and
/// settles at full volume without a jump at either end, so waking
/// to music feels gradual instead of sudden.
pub fn alarm_fade_gain(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Plan one transition from outgoing track A to incoming track B.
/// `preset`: 0 = Auto, 1 = Fade, 2 = Rise, 3 = BassSwap, 4 = EchoOut,
/// 6 = Blend, 7 = FilterSweep, 8 = DropCut (5 = Custom never reaches
/// the planner; Java sends 0 for it and draws its own curves).
/// `bars_override`: 0 = automatic length, or 2/4/8/16/32 bars (4 beats each).
/// Returns [score, exitSec, entrySec, durationBeats, durationSec,
/// tempoRatio, presetUsed]:
/// * score is `automix_compat`, or -1 when a bpm is missing — then the
///   plan is a short fallback fade ending at the end of A.
/// * exitSec is the last 16-beat phrase boundary of A that starts before
///   its outro and still lets the transition finish inside the track.
/// * entrySec is a phrase boundary of B chosen so B reaches the end of
///   its intro as the transition completes (long intros are skipped).
/// * tempoRatio is the playback rate for B during the transition so its
///   beats line up with A, folding half/double time and clamped to
///   0.94..=1.06 so it never sounds chipmunked or dragged.
/// Weak matches (score < 35) get a short 4-beat transition instead of a
/// long blend that would clash; an explicit bars override wins over
/// that rule.
#[allow(clippy::too_many_arguments)]
pub fn automix_plan_transition(
    bpm_a: f32,
    phase_a: f32,
    cam_num_a: i32,
    cam_letter_a: i32,
    energy_a: f32,
    outro_a: f32,
    dur_a: f32,
    bpm_b: f32,
    phase_b: f32,
    cam_num_b: i32,
    cam_letter_b: i32,
    energy_b: f32,
    intro_b: f32,
    preset: i32,
    bars_override: i32,
) -> [f32; 7] {
    let (bpm_a, bpm_b) = (sane(bpm_a), sane(bpm_b));
    let (phase_a, phase_b) = (sane(phase_a).max(0.0), sane(phase_b).max(0.0));
    let (outro_a, dur_a, intro_b) = (sane(outro_a), sane(dur_a), sane(intro_b));
    let preset_valid = matches!(preset, 1 | 2 | 3 | 4 | 6 | 7 | 8);
    if bpm_a <= 0.0 || bpm_b <= 0.0 {
        // Unanalyzed fallback still honors a chosen preset's shape:
        // DropCut stays short, Blend gets room, the rest fade.
        let fallback_sec = match preset {
            8 => 3.0,
            7 => 5.0,
            6 => 8.0,
            _ => 6.0,
        };
        return [
            -1.0,
            (dur_a - fallback_sec).max(0.0),
            0.0,
            0.0,
            fallback_sec,
            1.0,
            (if preset_valid { preset } else { 1 }) as f32,
        ];
    }

    let score = automix_compat(
        bpm_a, cam_num_a, cam_letter_a, energy_a, bpm_b, cam_num_b, cam_letter_b, energy_b,
    );
    let weak = score < 35.0;
    let preset_used = if preset_valid {
        preset
    } else if weak || score < 50.0 {
        4 // EchoOut: leave cleanly instead of blending a clash
    } else if score >= 90.0 && clamp01(energy_a) < 0.55 && clamp01(energy_b) < 0.55 {
        6 // Blend: calm pair that matches beautifully, blend it long
    } else if score >= 80.0 && clamp01(energy_a) >= 0.55 && clamp01(energy_b) >= 0.55 {
        3 // BassSwap: two confident, energetic tracks
    } else if clamp01(energy_b) > clamp01(energy_a) + 0.25 {
        2 // Rise: the set is building up
    } else {
        1 // Fade
    };

    let mut duration_beats: f32 = if [2, 4, 8, 16, 32].contains(&bars_override) {
        bars_override as f32 * 4.0
    } else if preset_used == 8 {
        // DropCut is a short, deliberate cut (2 bars) even for a weak
        // pair — cutting is exactly how a clash is avoided.
        8.0
    } else if weak {
        4.0
    } else {
        let mut bars: f32 = if score >= 75.0 { 8.0 } else { 4.0 };
        match preset_used {
            3 if score >= 60.0 => bars = bars.max(8.0),
            2 | 4 => bars = bars.min(4.0),
            // Blend runs long: 8 bars at least, 16 for a great match.
            6 => bars = if score >= 85.0 { 16.0 } else { bars.max(8.0) },
            // FilterSweep is a medium handover: 4-8 bars.
            7 => bars = bars.clamp(4.0, 8.0),
            _ => {}
        }
        bars * 4.0
    };
    let beat_a = 60.0 / bpm_a;
    let beat_b = 60.0 / bpm_b;
    let mut duration_sec = duration_beats * beat_a;
    if dur_a > 0.0 && duration_sec > dur_a * 0.75 {
        duration_sec = dur_a * 0.75;
        duration_beats = duration_sec / beat_a;
    }

    // Rate for B so its beats match A, half/double folded, ±6% max.
    let mut tempo_ratio = bpm_a / bpm_b;
    while tempo_ratio > std::f32::consts::SQRT_2 {
        tempo_ratio /= 2.0;
    }
    while tempo_ratio < std::f32::consts::FRAC_1_SQRT_2 {
        tempo_ratio *= 2.0;
    }
    let tempo_ratio = tempo_ratio.clamp(0.94, 1.06);

    // Exit: last 16-beat phrase boundary before A's outro that still
    // leaves room for the whole transition inside the track.
    let outro = if outro_a > 0.0 {
        if dur_a > 0.0 {
            outro_a.min(dur_a)
        } else {
            outro_a
        }
    } else {
        dur_a
    };
    let phrase_a = 16.0 * beat_a;
    let mut latest_start = outro - beat_a * 0.25;
    if dur_a > 0.0 {
        latest_start = latest_start.min(dur_a - duration_sec);
    }
    let exit_sec = if latest_start <= phase_a {
        latest_start.max(0.0)
    } else {
        let k = ((latest_start - phase_a) / phrase_a).floor();
        phase_a + k * phrase_a
    };

    // Entry: phrase boundary of B so its intro ends as the fade does.
    let phrase_b = 16.0 * beat_b;
    let entry_sec = if intro_b <= 0.0 {
        phase_b
    } else {
        let target = intro_b - duration_beats * beat_b;
        if target <= phase_b {
            phase_b
        } else {
            let k = ((target - phase_b) / phrase_b).floor();
            phase_b + k * phrase_b
        }
    };

    [
        score,
        exit_sec.max(0.0),
        entry_sec.max(0.0),
        duration_beats,
        duration_sec,
        tempo_ratio,
        preset_used as f32,
    ]
}

/// Biased autocorrelation of a mean-removed envelope at one lag.
/// Dividing by the full length (not n - lag) mildly penalizes long lags,
/// which helps against picking double-period (half-tempo) peaks.
fn autocorr_at(x: &[f32], lag: usize) -> f64 {
    if lag >= x.len() {
        return 0.0;
    }
    let mut sum = 0f64;
    for i in 0..x.len() - lag {
        sum += x[i] as f64 * x[i + lag] as f64;
    }
    sum / x.len() as f64
}

/// Mild tempo prior: full weight inside the preferred 90..=150 BPM band,
/// tapering outside it so octave errors lose to a plausible tempo.
fn tempo_prior(bpm: f32) -> f64 {
    if (90.0..=150.0).contains(&bpm) {
        1.0
    } else {
        let dist = if bpm < 90.0 { 90.0 - bpm } else { bpm - 150.0 };
        (1.0 - dist as f64 * 0.006).max(0.6)
    }
}

/// 12-bin chroma (pitch-class energy, C first) via Goertzel filters on
/// every semitone from C2 to E6, summed over octaves with a mild bass
/// emphasis (the bass root usually defines the key). Up to 24 Hann-
/// windowed segments are spread across the track, each normalized and
/// weighted by its RMS so quiet intros do not outvote the body.
/// Returns None for silence / too-short input.
fn chroma_of(pcm: &[f32], sample_rate: f32) -> Option<[f64; 12]> {
    let seg_len = pcm.len().min(4096);
    if seg_len < 512 {
        return None;
    }
    let segments = if pcm.len() <= seg_len {
        1
    } else {
        ((pcm.len() - seg_len) / (seg_len / 2) + 1).clamp(1, 24)
    };
    let hann: Vec<f64> = (0..seg_len)
        .map(|i| 0.5 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / (seg_len - 1) as f64).cos())
        .collect();
    let mut total = [0f64; 12];
    let mut weight_sum = 0f64;
    for s in 0..segments {
        let start = if segments == 1 {
            0
        } else {
            s * (pcm.len() - seg_len) / (segments - 1)
        };
        let seg = &pcm[start..start + seg_len];
        let rms = (seg.iter().map(|&x| (sane(x) as f64).powi(2)).sum::<f64>() / seg_len as f64)
            .sqrt();
        if rms < 1e-4 {
            continue;
        }
        let mut chroma = [0f64; 12];
        for midi in 36..=88i32 {
            let freq = 440.0 * 2f64.powf((midi - 69) as f64 / 12.0);
            if freq > sample_rate as f64 * 0.45 {
                continue;
            }
            let coeff = 2.0 * (2.0 * std::f64::consts::PI * freq / sample_rate as f64).cos();
            let (mut s1, mut s2) = (0f64, 0f64);
            for (i, &x) in seg.iter().enumerate() {
                let s0 = sane(x) as f64 * hann[i] + coeff * s1 - s2;
                s2 = s1;
                s1 = s0;
            }
            let power = (s1 * s1 + s2 * s2 - coeff * s1 * s2).max(0.0);
            let magnitude = power.sqrt() / seg_len as f64;
            let bass_weight = 2f64.powf(-(midi - 48) as f64 / 24.0);
            chroma[(midi % 12) as usize] += magnitude * bass_weight;
        }
        let sum: f64 = chroma.iter().sum();
        if sum <= 0.0 {
            continue;
        }
        for i in 0..12 {
            total[i] += chroma[i] / sum * rms;
        }
        weight_sum += rms;
    }
    if weight_sum <= 0.0 {
        return None;
    }
    for v in total.iter_mut() {
        *v /= weight_sum;
    }
    Some(total)
}

/// Pearson correlation of two 12-vectors (chroma vs a key profile).
fn correlation12(a: &[f64; 12], b: &[f64; 12]) -> f64 {
    let mean_a: f64 = a.iter().sum::<f64>() / 12.0;
    let mean_b: f64 = b.iter().sum::<f64>() / 12.0;
    let (mut num, mut den_a, mut den_b) = (0f64, 0f64, 0f64);
    for i in 0..12 {
        num += (a[i] - mean_a) * (b[i] - mean_b);
        den_a += (a[i] - mean_a).powi(2);
        den_b += (b[i] - mean_b).powi(2);
    }
    let den = (den_a * den_b).sqrt();
    if den <= 0.0 {
        0.0
    } else {
        num / den
    }
}

/// Analyze mono PCM (expected 11025 Hz from the shell, but any rate
/// works) and return the 812-float Automix feature vector:
/// [bpm, beatPhaseSec, tonic, mode, camelotNumber, camelotLetter,
/// confidence, energy, introEndSec, outroStartSec, phraseBeats,
/// durationSec, 200 waveform peaks, then 200 low-band, 200 mid-band
/// and 200 high-band peaks for the colored editor waveform]. bpm is
/// 0 and tonic -1 when they
/// cannot be determined (silence, too short, no clear pulse/key).
///
/// Tempo: onset envelope from positive frame-energy differences
/// (~1024-sample frames, ~256-sample hop at 11025 Hz), autocorrelation
/// over 60..=180 BPM with a 90..=150 prior, half/double resolution and
/// parabolic period refinement; beat phase by folding the envelope
/// modulo the period. Key: Goertzel chroma matched against the
/// Krumhansl-Schmuckler major/minor profiles for every tonic.
pub fn automix_analyze(pcm: &[f32], sample_rate: i32) -> Vec<f32> {
    let mut out = vec![0.0f32; 812];
    out[2] = -1.0; // tonic unknown until proven
    out[10] = 16.0; // phraseBeats default
    if sample_rate <= 0 || pcm.is_empty() {
        return out;
    }
    let sr = sample_rate as f32;
    let duration = pcm.len() as f32 / sr;
    out[11] = duration;

    // Overall level and the 200 waveform peaks (max per bucket,
    // normalized so the loudest bucket is 1).
    let mut sum_sq = 0f64;
    let mut peak_all = 0f32;
    for &x in pcm {
        let v = sane(x);
        sum_sq += (v as f64) * (v as f64);
        peak_all = peak_all.max(v.abs());
    }
    let rms = (sum_sq / pcm.len() as f64).sqrt() as f32;
    out[7] = clamp01(1.0 - (-3.0 * rms).exp());
    for i in 0..200 {
        let start = i * pcm.len() / 200;
        let end = ((i + 1) * pcm.len() / 200).max(start + 1).min(pcm.len());
        let mut bucket = 0f32;
        for &x in &pcm[start..end] {
            bucket = bucket.max(sane(x).abs());
        }
        out[12 + i] = if peak_all > 0.0 {
            bucket / peak_all
        } else {
            0.0
        };
    }
    // Frequency-band peaks per bucket for the colored waveform:
    // two one-pole lowpasses split low (<~250 Hz), mid and high
    // (>~2.5 kHz). RMS per bucket, normalized per band.
    {
        let alpha = |fc: f32| {
            let x = 2.0 * std::f32::consts::PI * fc / sr;
            x / (x + 1.0)
        };
        let (a_low, a_mid) = (alpha(250.0), alpha(2500.0));
        let (mut lp_low, mut lp_mid) = (0f32, 0f32);
        let mut band_sq = [[0f64; 200]; 3];
        let mut band_n = [0usize; 200];
        for (i, &x) in pcm.iter().enumerate() {
            let v = sane(x);
            lp_low += a_low * (v - lp_low);
            lp_mid += a_mid * (v - lp_mid);
            let bucket = (i * 200 / pcm.len()).min(199);
            let parts = [lp_low, lp_mid - lp_low, v - lp_mid];
            for b in 0..3 {
                band_sq[b][bucket] += (parts[b] as f64) * (parts[b] as f64);
            }
            band_n[bucket] += 1;
        }
        for b in 0..3 {
            let mut rms = [0f32; 200];
            let mut max_rms = 0f32;
            for i in 0..200 {
                rms[i] = if band_n[i] > 0 {
                    (band_sq[b][i] / band_n[i] as f64).sqrt() as f32
                } else { 0.0 };
                max_rms = max_rms.max(rms[i]);
            }
            for i in 0..200 {
                out[212 + b * 200 + i] = if max_rms > 0.0 {
                    clamp01(rms[i] / max_rms)
                } else { 0.0 };
            }
        }
    }
    if peak_all < 1e-4 {
        out[9] = duration; // silence: outro is the whole (empty) track
        return out;
    }

    // Frame energies via a prefix sum of squares: ~1024-sample windows
    // every ~256 samples at 11025 Hz, scaled with the sample rate.
    let hop = ((sr * 0.02322).round() as usize).clamp(32, 4096);
    let window = hop * 4;
    let frames = if pcm.len() >= window {
        (pcm.len() - window) / hop + 1
    } else {
        0
    };
    let mut frame_energy: Vec<f32> = Vec::new();
    if frames > 0 {
        let mut prefix = vec![0f64; pcm.len() + 1];
        for (i, &x) in pcm.iter().enumerate() {
            let v = sane(x) as f64;
            prefix[i + 1] = prefix[i] + v * v;
        }
        frame_energy = (0..frames)
            .map(|i| {
                let s = prefix[i * hop + window] - prefix[i * hop];
                (s / window as f64).sqrt() as f32
            })
            .collect();
    }
    let fps = sr / hop as f32;

    // ---- Tempo and beat phase -------------------------------------------
    let mut tempo_confidence = 0.0f32;
    if duration >= 4.0 && frames > 16 {
        // Onset envelope: positive energy jumps, lightly smoothed.
        let mut env = vec![0.0f32; frames];
        for i in 1..frames {
            env[i] = (frame_energy[i] - frame_energy[i - 1]).max(0.0);
        }
        let raw = env.clone();
        for i in 0..frames {
            let prev = if i > 0 { raw[i - 1] } else { raw[i] };
            let next = if i + 1 < frames { raw[i + 1] } else { raw[i] };
            env[i] = 0.25 * prev + 0.5 * raw[i] + 0.25 * next;
        }
        let env_mean = env.iter().sum::<f32>() / frames as f32;
        let energy_mean = frame_energy.iter().sum::<f32>() / frames as f32;
        // A sustained pad has almost no onsets; do not invent a tempo.
        if energy_mean > 0.0 && env_mean > 0.02 * energy_mean {
            let centered: Vec<f32> = env.iter().map(|&v| v - env_mean).collect();
            let r0 = autocorr_at(&centered, 0);
            let min_lag = ((fps * 60.0 / 180.0).floor() as usize).max(1);
            let max_lag = ((fps * 60.0 / 60.0).ceil() as usize).min(frames / 2);
            if r0 > 0.0 && max_lag > min_lag + 1 {
                let mut scores = vec![f64::MIN; max_lag + 2];
                let mut best_lag = min_lag;
                for lag in min_lag..=max_lag {
                    let bpm = 60.0 * fps / lag as f32;
                    scores[lag] = autocorr_at(&centered, lag) * tempo_prior(bpm);
                    if scores[lag] > scores[best_lag] {
                        best_lag = lag;
                    }
                }
                // Half/double resolution: if the winner sits outside the
                // preferred band but its octave sits inside it with
                // nearly the same autocorrelation strength, take the
                // octave.
                for _ in 0..2 {
                    let bpm = 60.0 * fps / best_lag as f32;
                    if (90.0..=150.0).contains(&bpm) {
                        break;
                    }
                    let mut switched = false;
                    for alt_bpm in [bpm * 2.0, bpm / 2.0] {
                        if (90.0..=150.0).contains(&alt_bpm) {
                            let alt_lag = (60.0 * fps / alt_bpm).round() as usize;
                            if (min_lag..=max_lag).contains(&alt_lag)
                                && alt_lag != best_lag
                                && autocorr_at(&centered, alt_lag)
                                    >= 0.85 * autocorr_at(&centered, best_lag)
                            {
                                best_lag = alt_lag;
                                switched = true;
                                break;
                            }
                        }
                    }
                    if !switched {
                        break;
                    }
                }
                let strength = autocorr_at(&centered, best_lag) / r0;
                if strength >= 0.08 {
                    // Parabolic refinement of the period for a decimal
                    // bpm instead of whole-frame steps.
                    let mut delta = 0.0f64;
                    if best_lag > min_lag && best_lag < max_lag {
                        let (a, b, c) = (
                            scores[best_lag - 1],
                            scores[best_lag],
                            scores[best_lag + 1],
                        );
                        let denom = a - 2.0 * b + c;
                        if denom != 0.0 {
                            delta = (0.5 * (a - c) / denom).clamp(-1.0, 1.0);
                        }
                    }
                    let period_frames = best_lag as f64 + delta;
                    let bpm = 60.0 * fps as f64 / period_frames;
                    if (55.0..=185.0).contains(&bpm) {
                        out[0] = bpm as f32;
                        tempo_confidence = clamp01(strength as f32 * 1.3);
                        // Beat phase: fold the envelope modulo the
                        // period and keep the offset collecting the
                        // most onset energy. Envelope frame i is
                        // timestamped at its window end minus one hop,
                        // which centers the onset timing error.
                        let mut best_phase = 0.0f64;
                        let mut best_fold = f64::MIN;
                        let steps = (period_frames * 4.0).ceil() as usize;
                        for s in 0..steps {
                            let phase = s as f64 / 4.0;
                            let mut fold = 0f64;
                            let mut t = phase;
                            while t < (frames - 1) as f64 {
                                let i = t.floor() as usize;
                                let frac = t - i as f64;
                                fold += env[i] as f64 * (1.0 - frac)
                                    + env[i + 1] as f64 * frac;
                                t += period_frames;
                            }
                            if fold > best_fold {
                                best_fold = fold;
                                best_phase = phase;
                            }
                        }
                        let beat_sec = 60.0 / bpm;
                        let phase_sec = (best_phase * hop as f64
                            + (window - hop) as f64)
                            / sr as f64;
                        out[1] = phase_sec.rem_euclid(beat_sec) as f32;
                    }
                }
            }
        }
    }

    // ---- Key -------------------------------------------------------------
    let mut key_confidence = 0.0f32;
    if let Some(chroma) = chroma_of(pcm, sr) {
        // Krumhansl-Schmuckler key profiles, tonic first.
        const MAJOR_PROFILE: [f64; 12] = [
            6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88,
        ];
        const MINOR_PROFILE: [f64; 12] = [
            6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17,
        ];
        let (mut best, mut second) = (f64::MIN, f64::MIN);
        let (mut best_tonic, mut best_mode) = (-1i32, 0i32);
        for tonic in 0..12i32 {
            for (mode, profile) in [(1i32, &MAJOR_PROFILE), (0i32, &MINOR_PROFILE)] {
                let mut rotated = [0f64; 12];
                for i in 0..12 {
                    rotated[i] = chroma[(tonic as usize + i) % 12];
                }
                let corr = correlation12(&rotated, profile);
                if corr > best {
                    second = best;
                    best = corr;
                    best_tonic = tonic;
                    best_mode = mode;
                } else if corr > second {
                    second = corr;
                }
            }
        }
        if best >= 0.35 {
            out[2] = best_tonic as f32;
            out[3] = best_mode as f32;
            let (num, letter) = camelot_for(best_tonic, best_mode);
            out[4] = num as f32;
            out[5] = letter as f32;
            key_confidence = clamp01((0.5 * best + 1.5 * (best - second)) as f32);
        }
    }

    out[6] = if out[0] > 0.0 && out[2] >= 0.0 {
        0.5 * tempo_confidence + 0.5 * key_confidence
    } else if out[0] > 0.0 {
        tempo_confidence * 0.7
    } else if out[2] >= 0.0 {
        key_confidence * 0.7
    } else {
        0.0
    };

    // ---- Phrase length, intro and outro ----------------------------------
    let phrase_beats = if duration >= 270.0 && tempo_confidence >= 0.45 {
        32.0
    } else {
        16.0
    };
    out[10] = phrase_beats;
    if frames > 0 {
        // ~1 second moving average of frame energy.
        let smooth_win = (fps.round() as usize).max(1);
        let mut energy_prefix = vec![0f64; frames + 1];
        for i in 0..frames {
            energy_prefix[i + 1] = energy_prefix[i] + frame_energy[i] as f64;
        }
        let smoothed: Vec<f32> = (0..frames)
            .map(|i| {
                let lo = i.saturating_sub(smooth_win / 2);
                let hi = (i + smooth_win / 2 + 1).min(frames);
                ((energy_prefix[hi] - energy_prefix[lo]) / (hi - lo) as f64) as f32
            })
            .collect();
        // Reference level: 90th percentile, so one loud hit cannot
        // define "full energy" for the whole track.
        let mut sorted = smoothed.clone();
        sorted.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
        let reference = sorted[((frames - 1) as f32 * 0.9) as usize];
        let threshold = 0.45 * reference;
        let frame_time = |i: usize| (i * hop + window / 2) as f32 / sr;
        let sustain = (fps * 2.0).round() as usize; // ~2 seconds
        // Intro ends at the first strong energy that stays strong.
        let mut intro = 0.0f32;
        for i in 0..frames {
            if smoothed[i] >= threshold {
                let hi = (i + sustain).min(frames);
                let strong = (i..hi)
                    .filter(|&j| smoothed[j] >= threshold * 0.8)
                    .count();
                if hi == i || strong * 10 >= (hi - i) * 7 {
                    intro = frame_time(i);
                    break;
                }
            }
        }
        // Outro starts after the last strong, sustained energy.
        let mut outro = duration;
        for i in (0..frames).rev() {
            if smoothed[i] >= threshold {
                let lo = i.saturating_sub(sustain);
                let strong = (lo..=i)
                    .filter(|&j| smoothed[j] >= threshold * 0.8)
                    .count();
                if strong * 10 >= (i + 1 - lo) * 7 {
                    outro = frame_time(i);
                    break;
                }
            }
        }
        let phrase_len = if out[0] > 0.0 {
            phrase_beats * 60.0 / out[0]
        } else {
            8.0
        };
        let mut outro_synthesized = false;
        if outro > duration - 1.5 {
            // Full energy to the very end: the outro is the last phrase.
            outro = (duration - phrase_len).max(intro);
            outro_synthesized = true;
        }
        if out[0] > 0.0 {
            // Align both points to phrase boundaries on the beat grid.
            // A measured outro aligns down to the start of its phrase;
            // a synthesized one (already one phrase before the end)
            // aligns to the nearest boundary so short tracks do not
            // lose a second phrase to rounding.
            let phase = out[1];
            let k = ((intro - phase) / phrase_len).round().max(0.0);
            intro = phase + k * phrase_len;
            let k = if outro_synthesized {
                ((outro - phase) / phrase_len).round()
            } else {
                ((outro - phase) / phrase_len).floor()
            };
            if k >= 0.0 {
                outro = phase + k * phrase_len;
            }
        }
        intro = intro.clamp(0.0, duration);
        outro = outro.clamp(0.0, duration);
        if outro <= intro {
            outro = (intro + phrase_len).min(duration);
            if outro <= intro {
                intro = (outro - phrase_len).max(0.0);
            }
        }
        out[8] = intro;
        out[9] = outro;
    } else {
        out[9] = duration;
    }
    out
}


// ----------------------------------------------------------------------------
// Local synced lyrics (v0.8.0): LRC parsing lives in Rust so the shell
// only renders lines. Sources are all on-device (imported .lrc, a
// sidecar .lrc next to the audio file, or embedded USLT/SYLT-style
// tags the shell extracts); nothing is fetched from the network.
// ----------------------------------------------------------------------------

/// One lyric line. `time_ms` is when the line becomes active.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LyricLine {
    pub time_ms: i64,
    pub text: String,
}

/// Parse one `[mm:ss.xx]`-style timestamp body (without brackets).
/// Accepts `[mm:ss]`, `[mm:ss.x]`, `[mm:ss.xx]`, `[mm:ss.xxx]` and
/// `[hh:mm:ss.xx]`. Returns milliseconds, or None for metadata tags
/// such as `[ti:Title]` / `[ar:Artist]` / `[length:03:30]`.
fn parse_lrc_timestamp(body: &str) -> Option<i64> {
    let body = body.trim();
    // Split off the fractional part after the last '.' or ','.
    let (main, frac_ms) = match body.rfind(['.', ',']) {
        Some(dot) => {
            let frac = &body[dot + 1..];
            if frac.is_empty() || frac.len() > 3 || !frac.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            let mut ms: i64 = frac.parse().ok()?;
            for _ in frac.len()..3 {
                ms *= 10;
            }
            (&body[..dot], ms)
        }
        None => (body, 0),
    };
    let parts: Vec<&str> = main.split(':').collect();
    let num = |part: &str| -> Option<i64> {
        if part.is_empty() || part.len() > 3 || !part.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        part.parse().ok()
    };
    let total_sec = match parts.len() {
        2 => num(parts[0])? * 60 + num(parts[1])?,
        3 => num(parts[0])? * 3600 + num(parts[1])? * 60 + num(parts[2])?,
        _ => return None,
    };
    // Seconds (and minutes in hh:mm:ss) must be a real clock value,
    // which also rejects [length:03:30]-style metadata (3 parts with
    // a non-numeric first part) and junk like [12:99.00].
    let last = num(parts[parts.len() - 1])?;
    if last >= 60 || (parts.len() == 3 && num(parts[1])? >= 60) {
        return None;
    }
    Some(total_sec * 1000 + frac_ms)
}

/// Parse LRC text into time-sorted lyric lines.
///
/// Handles a UTF-8 BOM, CRLF, metadata tags (`[ti:]`, `[ar:]`, …,
/// ignored), several timestamps sharing one line
/// (`[00:10.00][00:40.00]chorus`), empty-text lines (kept as
/// instrumental markers), and `[offset:+/-ms]`: a positive offset
/// makes lines appear sooner, so it is subtracted from every stamp.
/// Plain text without timestamps yields an empty vec; the shell
/// shows that as unsynced lyrics instead.
pub fn parse_lrc(text: &str) -> Vec<LyricLine> {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    let mut offset_ms: i64 = 0;
    let mut lines: Vec<LyricLine> = Vec::new();
    for raw in text.lines() {
        let mut rest = raw.trim_start();
        let mut stamps: Vec<i64> = Vec::new();
        // Consume leading [tag] groups: timestamps collect, an
        // offset tag sets the shift, other metadata is skipped.
        while rest.starts_with('[') {
            let Some(close) = rest.find(']') else { break };
            let body = &rest[1..close];
            if let Some(ms) = parse_lrc_timestamp(body) {
                stamps.push(ms);
            } else if let Some(value) = body
                .split_once(':')
                .filter(|(key, _)| key.trim().eq_ignore_ascii_case("offset"))
                .map(|(_, value)| value.trim())
            {
                if let Ok(parsed) = value.parse::<i64>() {
                    offset_ms = parsed;
                }
            }
            rest = rest[close + 1..].trim_start();
        }
        if stamps.is_empty() {
            continue;
        }
        let lyric = rest.trim().to_string();
        for stamp in stamps {
            lines.push(LyricLine {
                time_ms: stamp,
                text: lyric.clone(),
            });
        }
    }
    for line in &mut lines {
        line.time_ms = (line.time_ms - offset_ms).max(0);
    }
    // Stable sort keeps same-time lines in file order.
    lines.sort_by_key(|line| line.time_ms);
    lines
}

/// Index of the line active at `position_ms`: the last line whose
/// stamp is at or before the position, or -1 before the first line.
/// `times_ms` must be sorted ascending (parse_lrc guarantees it).
pub fn active_lyric_index(times_ms: &[i64], position_ms: i64) -> i32 {
    let mut lo = 0usize;
    let mut hi = times_ms.len();
    while lo < hi {
        let mid = lo + (hi - lo) / 2;
        if times_ms[mid] <= position_ms {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    lo as i32 - 1
}

// -----------------------------------------------------------------------------
// Minimal manual JNI bridge (no jni crate, no external dependencies).
// JNI function-table indices are stable parts of the JNI specification:
// NewString = 163, GetStringLength = 164, GetStringChars = 165,
// ReleaseStringChars = 166. UTF-16 keeps Arabic titles exact.
// -----------------------------------------------------------------------------

type JNIEnv = *mut c_void;
type JObject = *mut c_void;
type JString = *mut c_void;

unsafe fn make_jstring(env: JNIEnv, value: &str) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let units: Vec<u16> = value.encode_utf16().collect();
    let table = *(env as *const *const *const c_void);
    let new_string: unsafe extern "C" fn(JNIEnv, *const u16, i32) -> JString =
        std::mem::transmute(*table.add(163));
    new_string(env, units.as_ptr(), units.len() as i32)
}

// Array access for the Automix bridge, same manual function-table
// approach. Indices: GetArrayLength = 171, NewIntArray = 179,
// NewFloatArray = 181, GetFloatArrayElements = 189,
// ReleaseFloatArrayElements = 197, SetIntArrayRegion = 211,
// SetFloatArrayRegion = 213.
unsafe fn read_float_array(env: JNIEnv, array: JObject) -> Vec<f32> {
    if env.is_null() || array.is_null() {
        return Vec::new();
    }
    let table = *(env as *const *const *const c_void);
    let get_length: unsafe extern "C" fn(JNIEnv, JObject) -> i32 =
        std::mem::transmute(*table.add(171));
    let length = get_length(env, array);
    if length <= 0 {
        return Vec::new();
    }
    let get_elements: unsafe extern "C" fn(JNIEnv, JObject, *mut u8) -> *mut f32 =
        std::mem::transmute(*table.add(189));
    let elements = get_elements(env, array, std::ptr::null_mut());
    if elements.is_null() {
        return Vec::new();
    }
    let values = std::slice::from_raw_parts(elements, length as usize).to_vec();
    let release: unsafe extern "C" fn(JNIEnv, JObject, *mut f32, i32) =
        std::mem::transmute(*table.add(197));
    release(env, array, elements, 2); // JNI_ABORT: we never modified it
    values
}

/// Read a Java string as UTF-16 (Arabic lyric text stays exact).
unsafe fn read_jstring(env: JNIEnv, value: JString) -> String {
    if env.is_null() || value.is_null() {
        return String::new();
    }
    let table = *(env as *const *const *const c_void);
    let get_length: unsafe extern "C" fn(JNIEnv, JString) -> i32 =
        std::mem::transmute(*table.add(164));
    let length = get_length(env, value);
    if length <= 0 {
        return String::new();
    }
    let get_chars: unsafe extern "C" fn(JNIEnv, JString, *mut u8) -> *const u16 =
        std::mem::transmute(*table.add(165));
    let chars = get_chars(env, value, std::ptr::null_mut());
    if chars.is_null() {
        return String::new();
    }
    let units = std::slice::from_raw_parts(chars, length as usize).to_vec();
    let release: unsafe extern "C" fn(JNIEnv, JString, *const u16) =
        std::mem::transmute(*table.add(166));
    release(env, value, chars);
    String::from_utf16_lossy(&units)
}

// GetIntArrayElements = 187, ReleaseIntArrayElements = 195.
unsafe fn read_int_array(env: JNIEnv, array: JObject) -> Vec<i32> {
    if env.is_null() || array.is_null() {
        return Vec::new();
    }
    let table = *(env as *const *const *const c_void);
    let get_length: unsafe extern "C" fn(JNIEnv, JObject) -> i32 =
        std::mem::transmute(*table.add(171));
    let length = get_length(env, array);
    if length <= 0 {
        return Vec::new();
    }
    let get_elements: unsafe extern "C" fn(JNIEnv, JObject, *mut u8) -> *mut i32 =
        std::mem::transmute(*table.add(187));
    let elements = get_elements(env, array, std::ptr::null_mut());
    if elements.is_null() {
        return Vec::new();
    }
    let values = std::slice::from_raw_parts(elements, length as usize).to_vec();
    let release: unsafe extern "C" fn(JNIEnv, JObject, *mut i32, i32) =
        std::mem::transmute(*table.add(195));
    release(env, array, elements, 2); // JNI_ABORT
    values
}

unsafe fn make_float_array(env: JNIEnv, values: &[f32]) -> JObject {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let table = *(env as *const *const *const c_void);
    let new_array: unsafe extern "C" fn(JNIEnv, i32) -> JObject =
        std::mem::transmute(*table.add(181));
    let array = new_array(env, values.len() as i32);
    if array.is_null() {
        return array;
    }
    let set_region: unsafe extern "C" fn(JNIEnv, JObject, i32, i32, *const f32) =
        std::mem::transmute(*table.add(213));
    set_region(env, array, 0, values.len() as i32, values.as_ptr());
    array
}

unsafe fn make_int_array(env: JNIEnv, values: &[i32]) -> JObject {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let table = *(env as *const *const *const c_void);
    let new_array: unsafe extern "C" fn(JNIEnv, i32) -> JObject =
        std::mem::transmute(*table.add(179));
    let array = new_array(env, values.len() as i32);
    if array.is_null() {
        return array;
    }
    let set_region: unsafe extern "C" fn(JNIEnv, JObject, i32, i32, *const i32) =
        std::mem::transmute(*table.add(211));
    set_region(env, array, 0, values.len() as i32, values.as_ptr());
    array
}

/// Smart Shuffle pick: choose the next track for `current` from the
/// whole queue. `features` holds 4 values per track
/// [bpm, camelotNumber, camelotLetter, energy] (bpm <= 0 = not
/// analyzed yet); `flags` holds 2 per track [playedThisCycle,
/// sameArtistAsCurrent] as 0/1.
///
/// Candidates already played this cycle are excluded until every
/// other track has played (freshness), then the cycle restarts.
/// Scoring reuses `automix_compat` (BPM + Camelot key + energy);
/// unanalyzed candidates get a neutral score so playback never waits
/// for analysis, and same-artist candidates are penalized when a
/// reasonable alternative exists. The final choice is a weighted
/// random draw (weights grow steeply with score), so good mixes are
/// likely but the order still feels like shuffle. `seed` makes the
/// draw reproducible in tests; the shell passes a fresh seed per
/// plan. Returns -1 when there is nothing to pick.
pub fn smart_shuffle_pick(
    features: &[f32],
    current: i32,
    flags: &[f32],
    seed: u64,
) -> i32 {
    let count = features.len() / 4;
    if count < 2 || current < 0 || current as usize >= count {
        return -1;
    }
    let current = current as usize;
    let feat = |i: usize| -> (f32, i32, i32, f32) {
        (
            sane(features[i * 4]),
            sane(features[i * 4 + 1]) as i32,
            sane(features[i * 4 + 2]) as i32,
            sane(features[i * 4 + 3]),
        )
    };
    let flag = |i: usize, slot: usize| -> bool {
        flags.get(i * 2 + slot).map(|v| sane(*v) > 0.5).unwrap_or(false)
    };
    let mut candidates: Vec<usize> = (0..count)
        .filter(|&i| i != current && !flag(i, 0))
        .collect();
    if candidates.is_empty() {
        // Cycle exhausted: everything may play again except current.
        candidates = (0..count).filter(|&i| i != current).collect();
    }
    let (cb, cn, cl, ce) = feat(current);
    let mut scored: Vec<(usize, f32)> = candidates
        .iter()
        .map(|&i| {
            let (b, n, l, e) = feat(i);
            let compat = automix_compat(cb, cn, cl, ce, b, n, l, e);
            // Neutral when either side is unanalyzed: analysis refines
            // future plans, it never blocks this one.
            let mut score = if compat < 0.0 { 45.0 } else { compat };
            if flag(i, 1) {
                score -= 28.0;
            }
            (i, score.clamp(2.0, 100.0))
        })
        .collect();
    // Avoid the same artist back-to-back when a reasonable
    // alternative exists (raw score >= 40, which includes neutral
    // unanalyzed tracks); otherwise the penalty above still lets
    // the best mix win.
    let reasonable_other = scored
        .iter()
        .any(|(i, score)| !flag(*i, 1) && *score >= 40.0);
    if reasonable_other {
        scored.retain(|(i, _)| !flag(*i, 1));
    }
    // Weighted draw: weight ~ (score/100)^4 keeps weak matches rare
    // without making the pick deterministic.
    let mut rng = if seed == 0 { 0x9E37_79B9_7F4A_7C15 } else { seed };
    let mut next = move || {
        rng ^= rng >> 12;
        rng ^= rng << 25;
        rng ^= rng >> 27;
        rng.wrapping_mul(0x2545_F491_4F6C_DD1D)
    };
    let total: f64 = scored
        .iter()
        .map(|(_, score)| ((*score as f64) / 100.0).powi(4) + 0.002)
        .sum();
    let mut draw = (next() % 1_000_000) as f64 / 1_000_000.0 * total;
    for (i, score) in &scored {
        draw -= ((*score as f64) / 100.0).powi(4) + 0.002;
        if draw <= 0.0 {
            return *i as i32;
        }
    }
    scored.last().map(|(i, _)| *i as i32).unwrap_or(-1)
}

/// Smart mixes ("Made for You" / "Play more like this"), built
/// entirely from the user's own library on-device: no catalog, no
/// network, no other listeners. `features` holds 4 values per track
/// [bpm, camelotNumber, camelotLetter, energy] (bpm <= 0 = not
/// analyzed yet); `signals` holds 4 per track [playCount, favorite
/// 0/1, recentScore 0..1 (1 = just played), sameArtistAsSeed 0/1].
///
/// Modes: 0 = Daily Mix (taste + a per-day jitter so it refreshes
/// daily), 1 = More Like This (seed first, then Automix-compatible
/// neighbours), 2 = Rediscover (loved once, not played lately),
/// 3 = High Energy, 4 = Chill. Selection scores taste/energy; the
/// final order is greedy by Automix compatibility so transitions
/// between consecutive tracks blend well. Unanalyzed tracks stay
/// eligible with neutral compatibility — playback never waits for
/// analysis. Returns at most `limit` track indices.
pub fn smart_mix(
    features: &[f32],
    signals: &[f32],
    mode: i32,
    seed_index: i32,
    limit: i32,
    seed: u64,
) -> Vec<i32> {
    let count = features.len() / 4;
    if count == 0 || limit <= 0 {
        return Vec::new();
    }
    let feat = |i: usize| -> (f32, i32, i32, f32) {
        (
            sane(features[i * 4]),
            sane(features[i * 4 + 1]) as i32,
            sane(features[i * 4 + 2]) as i32,
            sane(features[i * 4 + 3]),
        )
    };
    let sig = |i: usize, slot: usize| -> f32 {
        signals.get(i * 4 + slot).map(|v| sane(*v)).unwrap_or(0.0)
    };
    // Taste: log-scaled plays (20 plays saturates), favorites weigh
    // heavily, recency is a gentle nudge.
    let taste = |i: usize| -> f32 {
        let plays = sig(i, 0).max(0.0);
        let play_score = ((1.0 + plays).ln() / 21.0f32.ln()).min(1.0) * 55.0;
        play_score + sig(i, 1).clamp(0.0, 1.0) * 30.0
            + clamp01(sig(i, 2)) * 15.0
    };
    let jitter = |i: usize| -> f32 {
        let mut h = seed ^ (i as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
        h ^= h >> 29;
        h = h.wrapping_mul(0xBF58_476D_1CE4_E5B9);
        h ^= h >> 32;
        (h % 1000) as f32 / 1000.0
    };
    let seed_ok = seed_index >= 0 && (seed_index as usize) < count;
    let base = |i: usize| -> f32 {
        let (bpm, _, _, energy) = feat(i);
        let analyzed = bpm > 0.0;
        let bpm_norm = ((bpm - 70.0) / 90.0).clamp(0.0, 1.0);
        match mode {
            1 => {
                if seed_ok && i == seed_index as usize {
                    return 1000.0;
                }
                let compat = if seed_ok {
                    let (sb, sn, sl, se) = feat(seed_index as usize);
                    let c = automix_compat(sb, sn, sl, se, bpm,
                        feat(i).1, feat(i).2, energy);
                    if c < 0.0 { 45.0 } else { c }
                } else {
                    45.0
                };
                compat + sig(i, 3).clamp(0.0, 1.0) * 18.0 + taste(i) * 0.15
            }
            2 => {
                // Loved once (plays or favorite), faded from recency.
                let loved = sig(i, 0) > 0.0 || sig(i, 1) > 0.5;
                if !loved {
                    return -100.0;
                }
                taste(i) * (1.0 - clamp01(sig(i, 2)) * 0.85)
                    + jitter(i) * 6.0
            }
            3 => {
                if analyzed {
                    clamp01(energy) * 70.0 + bpm_norm * 20.0 + taste(i) * 0.2
                } else {
                    taste(i) * 0.5
                }
            }
            4 => {
                if analyzed {
                    (1.0 - clamp01(energy)) * 70.0
                        + (1.0 - bpm_norm) * 15.0 + taste(i) * 0.2
                } else {
                    taste(i) * 0.5
                }
            }
            _ => taste(i) + jitter(i) * 18.0,
        }
    };
    let mut scored: Vec<(usize, f32)> =
        (0..count).map(|i| (i, base(i))).collect();
    scored.retain(|(_, s)| *s > -50.0);
    scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
    scored.truncate(limit as usize);
    if scored.is_empty() {
        return Vec::new();
    }
    // Greedy order: start from the strongest pick (the seed in mode
    // 1), then keep choosing the remaining track that blends best
    // with the previous one, with its selection score as a tiebreak.
    let mut remaining = scored;
    let mut order: Vec<i32> = Vec::new();
    let first = remaining.remove(0);
    order.push(first.0 as i32);
    let mut current = first.0;
    while !remaining.is_empty() {
        let (cb, cn, cl, ce) = feat(current);
        let mut best = 0usize;
        let mut best_score = f32::MIN;
        for (pos, (cand, cand_base)) in remaining.iter().enumerate() {
            let (b, n, l, e) = feat(*cand);
            let compat = automix_compat(cb, cn, cl, ce, b, n, l, e);
            let compat = if compat < 0.0 { 45.0 } else { compat };
            let score = compat * 0.7 + cand_base.min(100.0) * 0.3;
            if score > best_score {
                best_score = score;
                best = pos;
            }
        }
        let next = remaining.remove(best);
        order.push(next.0 as i32);
        current = next.0;
    }
    order
}

macro_rules! jni_int {
    ($name:ident, $body:expr) => {
        #[no_mangle]
        pub extern "C" fn $name(_env: JNIEnv, _class: JObject) -> i32 {
            $body
        }
    };
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_setPlaylistSize(
    _env: JNIEnv,
    _class: JObject,
    count: i32,
) {
    set_playlist_size(count);
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_setCurrent(
    _env: JNIEnv,
    _class: JObject,
    index: i32,
) -> i32 {
    set_current(index)
}

jni_int!(Java_com_belal_rustmusic_RustCore_current, current());
jni_int!(Java_com_belal_rustmusic_RustCore_prevTrack, prev_track());
jni_int!(Java_com_belal_rustmusic_RustCore_cycleRepeat, cycle_repeat());
jni_int!(Java_com_belal_rustmusic_RustCore_repeatMode, repeat_mode());

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nextTrack(
    _env: JNIEnv,
    _class: JObject,
    auto: u8,
) -> i32 {
    next_track(auto != 0)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_toggleShuffle(
    _env: JNIEnv,
    _class: JObject,
) -> u8 {
    u8::from(toggle_shuffle())
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_shuffleOn(
    _env: JNIEnv,
    _class: JObject,
) -> u8 {
    u8::from(shuffle_on())
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_barHeight(
    _env: JNIEnv,
    _class: JObject,
    bar: i32,
    time_ms: i64,
    playing: u8,
    seed: i32,
) -> f32 {
    bar_height(bar, time_ms, playing != 0, seed)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_progressPermille(
    _env: JNIEnv,
    _class: JObject,
    position_ms: i64,
    duration_ms: i64,
) -> i32 {
    progress_permille(position_ms, duration_ms)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_formatTime(
    env: JNIEnv,
    _class: JObject,
    ms: i64,
) -> JString {
    unsafe { make_jstring(env, &format_time(ms)) }
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_formatRemaining(
    env: JNIEnv,
    _class: JObject,
    position_ms: i64,
    duration_ms: i64,
) -> JString {
    unsafe { make_jstring(env, &format_remaining(position_ms, duration_ms)) }
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_accentColor(
    _env: JNIEnv,
    _class: JObject,
    r: i32,
    g: i32,
    b: i32,
) -> i32 {
    accent_color(r, g, b)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_easeSpring(
    _env: JNIEnv,
    _class: JObject,
    t: f32,
) -> f32 {
    ease_spring(t)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_peekNext(
    _env: JNIEnv,
    _class: JObject,
    auto: u8,
) -> i32 {
    peek_next(auto != 0)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_crossfadeGain(
    _env: JNIEnv,
    _class: JObject,
    t: f32,
    incoming: u8,
) -> f32 {
    crossfade_gain(t, incoming != 0)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_crossfadeGainStyle(
    _env: JNIEnv,
    _class: JObject,
    t: f32,
    incoming: u8,
    style: i32,
) -> f32 {
    crossfade_gain_style(t, incoming != 0, style)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeAlarmFadeGain(
    _env: JNIEnv,
    _class: JObject,
    t: f32,
) -> f32 {
    alarm_fade_gain(t)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeReorderTarget(
    _env: JNIEnv,
    _class: JObject,
    len: i32,
    from: i32,
    delta: i32,
) -> i32 {
    reorder_target(len, from, delta)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativePinnedKeyKind(
    env: JNIEnv,
    _class: JObject,
    key: JString,
) -> i32 {
    pinned_key_kind(&unsafe { read_jstring(env, key) })
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeWidgetLayoutTier(
    _env: JNIEnv,
    _class: JObject,
    min_width_dp: i32,
    min_height_dp: i32,
) -> i32 {
    widget_layout_tier(min_width_dp, min_height_dp)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_eqPresetBand(
    _env: JNIEnv,
    _class: JObject,
    preset: i32,
    band: i32,
) -> i32 {
    eq_preset_band(preset, band)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeCustomCurve(
    env: JNIEnv,
    _class: JObject,
    points: JObject,
    t: f32,
) -> f32 {
    let pts = unsafe { read_float_array(env, points) };
    automix_custom_curve(&pts, t)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeAnalyze(
    env: JNIEnv,
    _class: JObject,
    pcm: JObject,
    sample_rate: i32,
) -> JObject {
    let samples = unsafe { read_float_array(env, pcm) };
    let features = automix_analyze(&samples, sample_rate);
    unsafe { make_float_array(env, &features) }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativePlanTransition(
    env: JNIEnv,
    _class: JObject,
    bpm_a: f32,
    phase_a: f32,
    cam_num_a: i32,
    cam_letter_a: i32,
    energy_a: f32,
    outro_a: f32,
    dur_a: f32,
    bpm_b: f32,
    phase_b: f32,
    cam_num_b: i32,
    cam_letter_b: i32,
    energy_b: f32,
    intro_b: f32,
    preset: i32,
    bars_override: i32,
) -> JObject {
    let plan = automix_plan_transition(
        bpm_a,
        phase_a,
        cam_num_a,
        cam_letter_a,
        energy_a,
        outro_a,
        dur_a,
        bpm_b,
        phase_b,
        cam_num_b,
        cam_letter_b,
        energy_b,
        intro_b,
        preset,
        bars_override,
    );
    unsafe { make_float_array(env, &plan) }
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeCompat(
    _env: JNIEnv,
    _class: JObject,
    bpm_a: f32,
    cam_num_a: i32,
    cam_letter_a: i32,
    energy_a: f32,
    bpm_b: f32,
    cam_num_b: i32,
    cam_letter_b: i32,
    energy_b: f32,
) -> f32 {
    automix_compat(
        bpm_a, cam_num_a, cam_letter_a, energy_a, bpm_b, cam_num_b, cam_letter_b, energy_b,
    )
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeMixCurve(
    _env: JNIEnv,
    _class: JObject,
    preset: i32,
    t: f32,
    channel: i32,
    intensity: f32,
) -> f32 {
    automix_mix_curve(preset, t, channel, intensity)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_setPlannedNext(
    _env: JNIEnv,
    _class: JObject,
    index: i32,
) -> i32 {
    set_planned_next(index)
}

jni_int!(Java_com_belal_rustmusic_RustCore_plannedNext, planned_next());

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeSmartShufflePick(
    env: JNIEnv,
    _class: JObject,
    features: JObject,
    current: i32,
    flags: JObject,
    seed: i64,
) -> i32 {
    let values = unsafe { read_float_array(env, features) };
    let flag_values = unsafe { read_float_array(env, flags) };
    smart_shuffle_pick(&values, current, &flag_values, seed as u64)
}

#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeSmartOrder(
    env: JNIEnv,
    _class: JObject,
    features: JObject,
    start_index: i32,
) -> JObject {
    let values = unsafe { read_float_array(env, features) };
    let order = automix_smart_order(&values, start_index);
    unsafe { make_int_array(env, &order) }
}


/// Mixed Playlist Smart Reorder for the shell; see
/// `mixed_playlist_order`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeMixedPlaylistOrder(
    env: JNIEnv,
    _class: JObject,
    features: JObject,
    start_index: i32,
) -> JObject {
    let values = unsafe { read_float_array(env, features) };
    let order = mixed_playlist_order(&values, start_index);
    unsafe { make_int_array(env, &order) }
}

/// Mixed Playlist average match for the shell; `order` rides in a
/// float array so the existing array reader is reused. See
/// `mixed_playlist_average`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeMixedPlaylistAverage(
    env: JNIEnv,
    _class: JObject,
    features: JObject,
    order: JObject,
) -> f32 {
    let values = unsafe { read_float_array(env, features) };
    let order_values = unsafe { read_float_array(env, order) };
    let order: Vec<i32> = order_values.iter().map(|v| *v as i32).collect();
    mixed_playlist_average(&values, &order)
}

/// Smart mix order for the shell; see `smart_mix`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeSmartMix(
    env: JNIEnv,
    _class: JObject,
    features: JObject,
    signals: JObject,
    mode: i32,
    seed_index: i32,
    limit: i32,
    seed: i64,
) -> JObject {
    let values = unsafe { read_float_array(env, features) };
    let signal_values = unsafe { read_float_array(env, signals) };
    let order = smart_mix(&values, &signal_values, mode, seed_index,
        limit, seed as u64);
    unsafe { make_int_array(env, &order) }
}

/// Parse LRC text in Rust. Returns one "timeMs<TAB>text" line per
/// lyric line, time-sorted; empty string when nothing is synced.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeParseLrc(
    env: JNIEnv,
    _class: JObject,
    text: JString,
) -> JString {
    let raw = unsafe { read_jstring(env, text) };
    let mut out = String::new();
    for line in parse_lrc(&raw) {
        if !out.is_empty() {
            out.push('\n');
        }
        out.push_str(&line.time_ms.to_string());
        out.push('\t');
        // Tabs/newlines cannot appear inside a line by construction
        // except a stray tab; keep the wire format unambiguous.
        out.push_str(&line.text.replace('\t', " "));
    }
    unsafe { make_jstring(env, &out) }
}

/// Active lyric line index for a position, or -1 before line one.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeActiveLyric(
    env: JNIEnv,
    _class: JObject,
    times_ms: JObject,
    position_ms: i64,
) -> i32 {
    let times: Vec<i64> = unsafe { read_int_array(env, times_ms) }
        .into_iter()
        .map(i64::from)
        .collect();
    active_lyric_index(&times, position_ms)
}

/// Replay chart bar heights (permille) from minutes listened per day.
/// Square-root scaling keeps short days visible; any listening at all
/// shows at least a small bar, silence stays flat.
fn replay_bars(day_minutes: &[i32]) -> Vec<i32> {
    let max = day_minutes.iter().copied().max().unwrap_or(0);
    if max <= 0 {
        return vec![0; day_minutes.len()];
    }
    day_minutes
        .iter()
        .map(|&m| {
            if m <= 0 {
                0
            } else {
                let scaled = ((m as f64 / max as f64).sqrt() * 1000.0).round() as i32;
                scaled.max(90).min(1000)
            }
        })
        .collect()
}

/// Current listening streak: consecutive days with listening, ending
/// today — or yesterday, so a quiet morning does not reset the count.
fn listening_streak(day_minutes: &[i32]) -> i32 {
    let mut i = day_minutes.len();
    if i > 0 && day_minutes[i - 1] <= 0 {
        i -= 1; // today is still young
    }
    let mut streak = 0;
    while i > 0 && day_minutes[i - 1] > 0 {
        streak += 1;
        i -= 1;
    }
    streak
}

/// Replay chart bars for the shell; see `replay_bars`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeReplayBars(
    env: JNIEnv,
    _class: JObject,
    day_minutes: JObject,
) -> JObject {
    let days = unsafe { read_int_array(env, day_minutes) };
    unsafe { make_int_array(env, &replay_bars(&days)) }
}

/// Listening streak for the shell; see `listening_streak`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeListeningStreak(
    env: JNIEnv,
    _class: JObject,
    day_minutes: JObject,
) -> i32 {
    let days = unsafe { read_int_array(env, day_minutes) };
    listening_streak(&days)
}


/// Advanced-search BPM/key filter (v0.13.0). `bpm_min`/`bpm_max` <= 0
/// mean unbounded on that side; `key_number` 0 = any Camelot number,
/// `key_letter` -1 = any, 0 = minor (A), 1 = major (B). A track with
/// no analysis (bpm <= 0 or no Camelot) never matches an active
/// filter, so filtered results are always mix-ready.
fn search_filter_match(
    bpm: f32,
    camelot_number: i32,
    camelot_letter: i32,
    bpm_min: f32,
    bpm_max: f32,
    key_number: i32,
    key_letter: i32,
) -> bool {
    if bpm_min > 0.0 || bpm_max > 0.0 {
        if !(30.0..=300.0).contains(&bpm) {
            return false;
        }
        if bpm_min > 0.0 && bpm < bpm_min {
            return false;
        }
        if bpm_max > 0.0 && bpm > bpm_max {
            return false;
        }
    }
    if key_number != 0 || key_letter >= 0 {
        if !(1..=12).contains(&camelot_number) {
            return false;
        }
        if key_number != 0 && camelot_number != key_number {
            return false;
        }
        if key_letter >= 0 && camelot_letter != key_letter {
            return false;
        }
    }
    true
}

/// Advanced-search ranking: title beats artist beats album, a prefix
/// match beats a substring, and taste (plays capped, favorite,
/// pinned) only breaks near-ties.
fn search_score(
    match_mask: i32,
    prefix_mask: i32,
    play_count: i32,
    favorite: bool,
    pinned: bool,
) -> i32 {
    let mut score = 0;
    if match_mask & 1 != 0 { score += 100; }
    if match_mask & 2 != 0 { score += 60; }
    if match_mask & 4 != 0 { score += 40; }
    if prefix_mask & 1 != 0 { score += 50; }
    if prefix_mask & 2 != 0 { score += 30; }
    if prefix_mask & 4 != 0 { score += 20; }
    score += play_count.clamp(0, 20);
    if favorite { score += 10; }
    if pinned { score += 10; }
    score
}

/// Advanced-search BPM/key filter for the shell; see
/// `search_filter_match`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeFilterMatch(
    _env: JNIEnv,
    _class: JObject,
    bpm: f32,
    camelot_number: i32,
    camelot_letter: i32,
    bpm_min: f32,
    bpm_max: f32,
    key_number: i32,
    key_letter: i32,
) -> u8 {
    u8::from(search_filter_match(
        bpm, camelot_number, camelot_letter, bpm_min, bpm_max,
        key_number, key_letter,
    ))
}

/// Advanced-search ranking score for the shell; see `search_score`.
#[no_mangle]
pub extern "C" fn Java_com_belal_rustmusic_RustCore_nativeSearchScore(
    _env: JNIEnv,
    _class: JObject,
    match_mask: i32,
    prefix_mask: i32,
    play_count: i32,
    favorite: u8,
    pinned: u8,
) -> i32 {
    search_score(match_mask, prefix_mask, play_count,
        favorite != 0, pinned != 0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn playlist_wraps_and_stops() {
        set_playlist_size(3);
        set_current(2);
        assert_eq!(next_track(true), -1); // repeat off: stop at the end
        assert_eq!(next_track(false), 0); // manual skip wraps
        assert_eq!(prev_track(), 2);
        cycle_repeat(); // repeat all
        set_current(2);
        assert_eq!(next_track(true), 0);
        cycle_repeat(); // repeat one
        assert_eq!(next_track(true), 0);
        cycle_repeat(); // back to off
        assert_eq!(repeat_mode(), 0);

        // Shuffle (same test: the player state is a global).
        set_playlist_size(5);
        set_current(2);
        assert!(toggle_shuffle());
        for _ in 0..20 {
            let before = current();
            assert_ne!(next_track(false), before);
        }
        assert!(!toggle_shuffle());
        // Freshness cycle: no repeats until every track has played.
        set_playlist_size(4);
        set_current(0);
        assert!(toggle_shuffle());
        let mut seen = vec![0];
        for _ in 0..3 {
            seen.push(next_track(false));
        }
        seen.sort_unstable();
        assert_eq!(seen, vec![0, 1, 2, 3]);
        assert!(next_track(false) >= 0); // new cycle starts cleanly
        assert!(!toggle_shuffle());

        // peek_next: same answers as next_track, zero state change.
        set_playlist_size(3);
        set_current(1);
        assert_eq!(peek_next(true), 2);
        assert_eq!(peek_next(false), 2);
        assert_eq!(current(), 1);
        set_current(2);
        assert_eq!(peek_next(true), -1); // end, repeat off: stop
        assert_eq!(peek_next(false), 0); // manual skip wraps
        assert_eq!(current(), 2);
        cycle_repeat(); // repeat all
        assert_eq!(peek_next(true), 0);
        cycle_repeat(); // repeat one
        assert_eq!(peek_next(true), 2); // current again
        assert_eq!(peek_next(false), 0); // manual still advances
        assert_eq!(current(), 2);
        cycle_repeat(); // back to off
        assert_eq!(repeat_mode(), 0);
        set_playlist_size(5);
        set_current(2);
        assert!(toggle_shuffle());
        assert_eq!(peek_next(true), -1); // nothing planned yet
        assert_eq!(peek_next(false), -1);
        // Smart Shuffle: a planned pick is peekable and is exactly
        // what next_track plays, then the plan is consumed.
        assert_eq!(set_planned_next(4), 4);
        assert_eq!(peek_next(true), 4);
        assert_eq!(peek_next(false), 4);
        assert_eq!(current(), 2); // peek changed nothing
        assert_eq!(next_track(false), 4);
        assert_eq!(planned_next(), -1);
        // Invalid plans (current / out of range) clear instead.
        assert_eq!(set_planned_next(4), -1);
        assert_eq!(set_planned_next(99), -1);
        assert_eq!(set_planned_next(0), 0);
        // Toggling shuffle off drops the plan.
        assert!(!toggle_shuffle());
        assert_eq!(planned_next(), -1);
        assert_eq!(peek_next(true), -1); // plain order: end, repeat off
        assert_eq!(peek_next(false), 0); // manual skip wraps
        set_playlist_size(1);
        set_current(0);
        assert_eq!(peek_next(true), -1);
        assert_eq!(peek_next(false), 0);

        // Manually queued priority (v0.26.0): a planned track wins
        // in plain sequential order too (shuffle off), peek mirrors
        // it without consuming it, and next_track consumes it.
        set_playlist_size(5);
        set_current(1);
        assert_eq!(set_planned_next(3), 3);
        assert_eq!(peek_next(true), 3);
        assert_eq!(peek_next(false), 3);
        assert_eq!(current(), 1); // peek changed nothing
        assert_eq!(next_track(true), 3);
        assert_eq!(planned_next(), -1); // plan consumed
        // Repeat-one on auto-advance still wins over a queued song,
        // and the plan survives for the manual skip that follows.
        cycle_repeat(); // repeat all
        cycle_repeat(); // repeat one
        assert_eq!(set_planned_next(4), 4);
        assert_eq!(peek_next(true), 3); // current again
        assert_eq!(next_track(true), 3);
        assert_eq!(planned_next(), 4); // kept, not consumed
        cycle_repeat(); // back to off
        assert_eq!(next_track(false), 4); // manual skip honors it
        assert_eq!(planned_next(), -1);
    }

    #[test]
    fn smart_shuffle_prefers_compatible_and_fresh() {
        // current: 120 BPM, 8A. Candidates: 1 = perfect match,
        // 2 = far tempo/key, 3 = unanalyzed, 4 = perfect but played.
        let features = [
            120.0, 8.0, 0.0, 0.5, // 0 current
            121.0, 8.0, 0.0, 0.5, // 1 perfect
            90.0, 2.0, 1.0, 0.9,  // 2 weak
            0.0, 0.0, 0.0, 0.0,   // 3 unanalyzed
            120.0, 8.0, 0.0, 0.5, // 4 perfect but played
        ];
        let mut flags = [0.0f32; 10];
        flags[4 * 2] = 1.0; // track 4 played this cycle
        let mut picks = [0usize; 5];
        for seed in 1..=400u64 {
            let pick = smart_shuffle_pick(&features, 0, &flags, seed * 7919);
            assert!((1..=3).contains(&pick), "pick {pick} must be fresh");
            picks[pick as usize] += 1;
        }
        // Compatible wins most draws, weak/unanalyzed still appear.
        assert!(picks[1] > picks[2] + picks[3], "picks {picks:?}");
        assert!(picks[3] > 0, "unanalyzed fallback reachable {picks:?}");

        // Same artist is avoided when a reasonable alternative exists.
        let mut artist_flags = [0.0f32; 10];
        artist_flags[1 * 2 + 1] = 1.0; // perfect match, same artist
        artist_flags[4 * 2] = 1.0;
        let mut same_artist = 0;
        for seed in 1..=400u64 {
            if smart_shuffle_pick(&features, 0, &artist_flags, seed * 104729) == 1 {
                same_artist += 1;
            }
        }
        assert!(same_artist < 80, "same artist picked {same_artist}/400");

        // Cycle exhausted: played flags reset, only current excluded.
        let all_played = [1.0f32; 10];
        for seed in 1..=50u64 {
            let pick = smart_shuffle_pick(&features, 0, &all_played, seed);
            assert!((1..=4).contains(&pick));
        }
        // Degenerate inputs never panic.
        assert_eq!(smart_shuffle_pick(&[], 0, &[], 1), -1);
        assert_eq!(smart_shuffle_pick(&features, 9, &flags, 1), -1);
        assert_eq!(smart_shuffle_pick(&features[..4], 0, &flags, 1), -1);
    }

    #[test]
    fn crossfade_is_equal_power() {
        assert_eq!(crossfade_gain(0.0, true), 0.0);
        assert!((crossfade_gain(1.0, true) - 1.0).abs() < 1e-6);
        assert!((crossfade_gain(0.0, false) - 1.0).abs() < 1e-6);
        assert!(crossfade_gain(1.0, false).abs() < 1e-6);
        for step in 0..=20 {
            let t = step as f32 / 20.0;
            let power = crossfade_gain(t, true).powi(2)
                + crossfade_gain(t, false).powi(2);
            assert!((power - 1.0).abs() < 1e-5, "t {t} power {power}");
        }
        // Out-of-range progress clamps instead of wrapping.
        assert_eq!(crossfade_gain(-1.0, true), 0.0);
        assert!((crossfade_gain(2.0, true) - 1.0).abs() < 1e-6);
    }

    #[test]
    fn crossfade_styles_hit_endpoints_and_shapes() {
        // Endpoints for every style: incoming 0 -> 1, outgoing 1 -> 0.
        for style in 0..3 {
            assert_eq!(crossfade_gain_style(0.0, true, style), 0.0, "style {style}");
            assert!(
                (crossfade_gain_style(1.0, true, style) - 1.0).abs() < 1e-6,
                "style {style}"
            );
            assert!(
                (crossfade_gain_style(0.0, false, style) - 1.0).abs() < 1e-6,
                "style {style}"
            );
            // (cos(pi/2) is ~0 but not exact in f32, hence the epsilon.)
            assert!(
                crossfade_gain_style(1.0, false, style).abs() < 1e-6,
                "style {style}"
            );
            // Monotonic in the right direction, always within 0..=1.
            let mut prev_in = -1.0f32;
            let mut prev_out = 2.0f32;
            for step in 0..=20 {
                let t = step as f32 / 20.0;
                let gain_in = crossfade_gain_style(t, true, style);
                let gain_out = crossfade_gain_style(t, false, style);
                assert!((0.0..=1.0).contains(&gain_in), "style {style} t {t}");
                assert!((0.0..=1.0).contains(&gain_out), "style {style} t {t}");
                assert!(gain_in >= prev_in, "style {style} t {t} incoming fell");
                assert!(gain_out <= prev_out, "style {style} t {t} outgoing rose");
                prev_in = gain_in;
                prev_out = gain_out;
            }
            // Out-of-range progress clamps for every style.
            assert_eq!(crossfade_gain_style(-1.0, true, style), 0.0);
            assert!((crossfade_gain_style(2.0, true, style) - 1.0).abs() < 1e-6);
            assert!(crossfade_gain_style(2.0, false, style).abs() < 1e-6);
        }

        // Style 0 is the original equal-power curve.
        for step in 0..=20 {
            let t = step as f32 / 20.0;
            assert_eq!(crossfade_gain_style(t, true, 0), crossfade_gain(t, true));
            assert_eq!(crossfade_gain_style(t, false, 0), crossfade_gain(t, false));
        }
        let mid0 = crossfade_gain_style(0.5, true, 0);
        assert!((mid0 - std::f32::consts::FRAC_1_SQRT_2).abs() < 1e-6);

        // Style 1 is exactly linear, gains summing to 1.
        assert_eq!(crossfade_gain_style(0.5, true, 1), 0.5);
        assert_eq!(crossfade_gain_style(0.5, false, 1), 0.5);
        assert_eq!(crossfade_gain_style(0.25, true, 1), 0.25);
        assert_eq!(crossfade_gain_style(0.25, false, 1), 0.75);
        for step in 0..=20 {
            let t = step as f32 / 20.0;
            let sum = crossfade_gain_style(t, true, 1)
                + crossfade_gain_style(t, false, 1);
            assert!((sum - 1.0).abs() < 1e-6, "t {t} sum {sum}");
        }

        // Style 2 is sharp: by the midpoint the incoming track already
        // dominates (0.75 vs 0.25), ahead of both other styles.
        assert_eq!(crossfade_gain_style(0.5, true, 2), 0.75);
        assert_eq!(crossfade_gain_style(0.5, false, 2), 0.25);
        assert!(
            crossfade_gain_style(0.25, true, 2) > crossfade_gain_style(0.25, true, 0)
        );
        assert!(
            crossfade_gain_style(0.25, false, 2) < crossfade_gain_style(0.25, false, 0)
        );

        // Unknown styles fall back to smooth.
        for style in [-1, 3, 99] {
            assert_eq!(
                crossfade_gain_style(0.5, true, style),
                crossfade_gain_style(0.5, true, 0)
            );
            assert_eq!(
                crossfade_gain_style(0.5, false, style),
                crossfade_gain_style(0.5, false, 0)
            );
        }
    }

    #[test]
    fn eq_presets_are_sane() {
        for preset in 0..9 {
            for band in 0..5 {
                let level = eq_preset_band(preset, band);
                assert!((-1500..=1500).contains(&level),
                    "preset {preset} band {band} level {level}");
            }
        }
        // Flat is flat; Bass Boost lifts the low band; Treble the top.
        for band in 0..5 {
            assert_eq!(eq_preset_band(0, band), 0);
        }
        assert!(eq_preset_band(1, 0) > eq_preset_band(1, 4));
        assert!(eq_preset_band(2, 4) > eq_preset_band(2, 0));
        assert_eq!(eq_preset_band(9, 0), 0);
        assert_eq!(eq_preset_band(0, 5), 0);
        assert_eq!(eq_preset_band(-1, -1), 0);
    }

    #[test]
    fn waveform_stays_in_range() {
        for bar in 0..9 {
            for t in (0..5000).step_by(137) {
                let h = bar_height(bar, t, true, 42);
                assert!((0.08..=1.0).contains(&h), "bar {bar} t {t} h {h}");
                let rest = bar_height(bar, t, false, 42);
                assert!((0.08..=1.0).contains(&rest));
            }
        }
    }

    #[test]
    fn time_and_progress() {
        assert_eq!(format_time(0), "0:00");
        assert_eq!(format_time(65_000), "1:05");
        assert_eq!(format_time(3_729_000), "1:02:09");
        assert_eq!(format_remaining(30_000, 181_000), "-2:31");
        assert_eq!(progress_permille(50, 200), 250);
        assert_eq!(progress_permille(10, 0), 0);
    }

    #[test]
    fn accent_is_opaque_and_lifted() {
        let c = accent_color(30, 30, 90);
        assert_eq!((c >> 24) & 0xFF, 0xFF);
        assert!((c & 0xFF) > 120, "blue channel should glow: {c:#x}");
        let gray = accent_color(90, 90, 90);
        assert_eq!((gray >> 24) & 0xFF, 0xFF);
    }

    #[test]
    fn spring_settles() {
        assert_eq!(ease_spring(0.0), 0.0);
        assert_eq!(ease_spring(1.0), 1.0);
        assert!(ease_spring(0.5) > 0.95);
    }

    // ---- Automix ---------------------------------------------------------

    /// Decaying 180 Hz pulses on every beat, first one at 0.13 s.
    fn click_track(bpm: f32, seconds: f32) -> Vec<f32> {
        let sr = 11025usize;
        let mut pcm = vec![0.0f32; (seconds * sr as f32) as usize];
        let mut t = 0.13f32;
        while t < seconds {
            let start = (t * sr as f32) as usize;
            for i in 0..300 {
                if start + i < pcm.len() {
                    let x = i as f32;
                    pcm[start + i] += 0.9
                        * (-x / 40.0).exp()
                        * (2.0 * std::f32::consts::PI * 180.0 * x / sr as f32).sin();
                }
            }
            t += 60.0 / bpm;
        }
        pcm
    }

    /// Sustained triangle-ish triad (odd harmonics, like a real triangle
    /// wave) at equal strength.
    fn triad_track(freqs: [f32; 3], seconds: f32) -> Vec<f32> {
        let sr = 11025f32;
        let count = (seconds * sr) as usize;
        (0..count)
            .map(|i| {
                let t = i as f32 / sr;
                freqs
                    .iter()
                    .map(|&f| {
                        let w = 2.0 * std::f32::consts::PI * f * t;
                        0.3 * (w.sin() - (3.0 * w).sin() / 9.0 + (5.0 * w).sin() / 25.0)
                    })
                    .sum::<f32>()
            })
            .collect()
    }

    #[test]
    fn automix_detects_click_tempo_and_phase() {
        for bpm in [120.0f32, 128.0] {
            let features = automix_analyze(&click_track(bpm, 16.0), 11025);
            assert_eq!(features.len(), 812);
            assert!(
                (features[0] - bpm).abs() <= 2.0,
                "expected {bpm} bpm, got {}",
                features[0]
            );
            // First pulse is at 0.13 s; phase is that modulo one beat.
            assert!(
                (features[1] - 0.13).abs() < 0.07,
                "bpm {bpm} phase {}",
                features[1]
            );
            assert!(features[6] > 0.0 && features[6] <= 1.0);
            assert!((features[11] - 16.0).abs() < 0.01);
            // Peaks are normalized: the loudest bucket is 1.
            let peak = features[12..212].iter().cloned().fold(0.0f32, f32::max);
            assert!((peak - 1.0).abs() < 1e-6, "peak {peak}");
            assert!(features[8] < features[9], "intro before outro");
        }
        // Silence and empty input fail cleanly instead of inventing data.
        let silent = automix_analyze(&vec![0.0; 11025 * 8], 11025);
        assert_eq!(silent[0], 0.0);
        assert_eq!(silent[2], -1.0);
        let empty = automix_analyze(&[], 11025);
        assert_eq!(empty.len(), 812);
        assert_eq!(empty[0], 0.0);
    }

    #[test]
    fn automix_detects_triad_keys() {
        // C major: C4 E4 G4 -> tonic C, major, Camelot 8B.
        let c_major = automix_analyze(&triad_track([261.63, 329.63, 392.00], 6.0), 11025);
        assert_eq!(c_major[2], 0.0, "C major tonic");
        assert_eq!(c_major[3], 1.0, "C major mode");
        assert_eq!(c_major[4], 8.0, "C major camelot number");
        assert_eq!(c_major[5], 1.0, "C major camelot letter B");
        // A minor: A3 C4 E4 -> tonic A, minor, Camelot 8A.
        let a_minor = automix_analyze(&triad_track([220.00, 261.63, 329.63], 6.0), 11025);
        assert_eq!(a_minor[2], 9.0, "A minor tonic");
        assert_eq!(a_minor[3], 0.0, "A minor mode");
        assert_eq!(a_minor[4], 8.0, "A minor camelot number");
        assert_eq!(a_minor[5], 0.0, "A minor camelot letter A");
        // Spot-check the rest of the wheel mapping.
        assert_eq!(camelot_for(7, 1), (9, 1)); // G major = 9B
        assert_eq!(camelot_for(5, 1), (7, 1)); // F major = 7B
        assert_eq!(camelot_for(6, 0), (11, 0)); // F# minor = 11A
        assert_eq!(camelot_for(2, 0), (7, 0)); // D minor = 7A
        assert_eq!(camelot_for(11, 1), (1, 1)); // B major = 1B
        assert_eq!(camelot_for(8, 0), (1, 0)); // G# minor = 1A
    }

    #[test]
    fn automix_camelot_compatibility() {
        let same = automix_compat(120.0, 8, 0, 0.7, 120.0, 8, 0, 0.7);
        let below = automix_compat(120.0, 8, 0, 0.7, 120.0, 7, 0, 0.7);
        let above = automix_compat(120.0, 8, 0, 0.7, 120.0, 9, 0, 0.7);
        let relative = automix_compat(120.0, 8, 0, 0.7, 120.0, 8, 1, 0.7);
        let far = automix_compat(120.0, 8, 0, 0.7, 120.0, 2, 1, 0.7);
        assert!(same > 95.0, "same {same}");
        assert!(below > 85.0 && above > 85.0, "neighbours {below} {above}");
        assert!(relative > 85.0, "relative {relative}");
        assert!(far < below - 25.0 && far < 70.0, "far {far}");
        // Half/double time counts as matching tempo.
        let folded = automix_compat(70.0, 8, 0, 0.7, 140.0, 8, 0, 0.7);
        assert!(folded > 95.0, "folded {folded}");
        // Missing bpm is reported, not guessed.
        assert_eq!(automix_compat(0.0, 8, 0, 0.7, 120.0, 8, 0, 0.7), -1.0);
        assert_eq!(automix_compat(120.0, 8, 0, 0.7, 0.0, 8, 0, 0.7), -1.0);
    }

    #[test]
    fn automix_mix_curves() {
        // Fade keeps total power ~constant (equal-power).
        for step in 0..=20 {
            let t = step as f32 / 20.0;
            let vol_out = automix_mix_curve(1, t, 0, 1.0);
            let vol_in = automix_mix_curve(1, t, 1, 1.0);
            let power = vol_out * vol_out + vol_in * vol_in;
            assert!((power - 1.0).abs() < 1e-5, "t {t} power {power}");
        }
        // Intensity 0 is the neutral linear fade.
        assert_eq!(automix_mix_curve(1, 0.25, 1, 0.0), 0.25);
        assert_eq!(automix_mix_curve(3, 0.75, 2, 0.0), 1.0);
        // BassSwap: outgoing bass leaves in the first half, incoming
        // bass arrives in the second.
        assert_eq!(automix_mix_curve(3, 0.0, 2, 1.0), 1.0);
        assert!(automix_mix_curve(3, 0.25, 2, 1.0) < automix_mix_curve(3, 0.0, 2, 1.0));
        assert!(automix_mix_curve(3, 0.5, 2, 1.0) < 0.01);
        assert_eq!(automix_mix_curve(3, 0.5, 3, 1.0), 0.0);
        assert!(automix_mix_curve(3, 0.75, 3, 1.0) > automix_mix_curve(3, 0.5, 3, 1.0));
        assert_eq!(automix_mix_curve(3, 1.0, 3, 1.0), 1.0);
        // Rise: effect swells mid-transition, incoming rises faster
        // than a plain fade.
        assert!(automix_mix_curve(2, 0.5, 4, 1.0) > automix_mix_curve(2, 0.0, 4, 1.0));
        assert!(automix_mix_curve(2, 0.5, 4, 1.0) > automix_mix_curve(2, 1.0, 4, 1.0));
        assert!(automix_mix_curve(2, 0.5, 1, 1.0) > automix_mix_curve(1, 0.5, 1, 1.0));
        // EchoOut: outgoing decays fast, effect is highest at the end.
        assert!(automix_mix_curve(4, 0.5, 0, 1.0) < automix_mix_curve(1, 0.5, 0, 1.0));
        assert!(automix_mix_curve(4, 1.0, 4, 1.0) > automix_mix_curve(4, 0.5, 4, 1.0));
        assert!(automix_mix_curve(4, 1.0, 0, 1.0) < 0.01);
        // Every preset/channel stays in range.
        for preset in [0, 1, 2, 3, 4, 6, 7, 8] {
            for channel in 0..=4 {
                for step in 0..=10 {
                    let v = automix_mix_curve(preset, step as f32 / 10.0, channel, 0.8);
                    assert!((0.0..=1.0).contains(&v), "preset {preset} ch {channel} v {v}");
                }
            }
        }
    }

    #[test]
    fn automix_new_presets_curves_and_planner() {
        // Blend: equal-power on a slower S, bass trades gently
        // (1 -> 0.35 out, 0.35 -> 1 in), light effect.
        assert_eq!(automix_mix_curve(6, 0.0, 0, 1.0), 1.0);
        assert_eq!(automix_mix_curve(6, 0.0, 1, 1.0), 0.0);
        assert!(automix_mix_curve(6, 1.0, 0, 1.0) < 0.01);
        assert_eq!(automix_mix_curve(6, 1.0, 1, 1.0), 1.0);
        assert!(
            automix_mix_curve(6, 0.25, 1, 1.0) < automix_mix_curve(1, 0.25, 1, 1.0),
            "Blend enters slower than Fade"
        );
        assert!((automix_mix_curve(6, 1.0, 2, 1.0) - 0.35).abs() < 1e-6);
        assert!((automix_mix_curve(6, 0.0, 3, 1.0) - 0.35).abs() < 1e-6);
        assert_eq!(automix_mix_curve(6, 1.0, 3, 1.0), 1.0);
        assert!(automix_mix_curve(6, 0.5, 4, 1.0) > 0.0);
        assert!(automix_mix_curve(6, 0.5, 4, 1.0) < 0.3, "Blend effect stays light");
        // FilterSweep: incoming bass closed early, opens late;
        // outgoing bass drains and volume holds then falls late;
        // effect peaks around 75%.
        assert!(automix_mix_curve(7, 0.4, 3, 1.0) < 0.1, "incoming bass closed early");
        assert!(automix_mix_curve(7, 0.55, 3, 1.0) < 0.1);
        assert!(automix_mix_curve(7, 0.85, 3, 1.0) > automix_mix_curve(7, 0.55, 3, 1.0));
        assert_eq!(automix_mix_curve(7, 1.0, 3, 1.0), 1.0);
        assert!(automix_mix_curve(7, 0.25, 2, 1.0) > automix_mix_curve(7, 0.75, 2, 1.0));
        assert!(automix_mix_curve(7, 1.0, 2, 1.0) < 0.2, "outgoing bass drained");
        assert!(automix_mix_curve(7, 0.5, 0, 1.0) > 0.8, "outgoing volume holds");
        assert!(automix_mix_curve(7, 1.0, 0, 1.0) < 0.01);
        assert_eq!(automix_mix_curve(7, 1.0, 1, 1.0), 1.0);
        assert!(automix_mix_curve(7, 0.75, 4, 1.0) > automix_mix_curve(7, 0.4, 4, 1.0));
        assert!(automix_mix_curve(7, 0.75, 4, 1.0) > automix_mix_curve(7, 1.0, 4, 1.0));
        // DropCut: silent incoming and full outgoing before the cut,
        // full incoming and silent outgoing after it, bass swaps at
        // the cut, light build effect before it.
        assert_eq!(automix_mix_curve(8, 0.7, 1, 1.0), 0.0, "incoming silent pre-cut");
        assert_eq!(automix_mix_curve(8, 0.7, 0, 1.0), 1.0, "outgoing full pre-cut");
        assert_eq!(automix_mix_curve(8, 0.9, 1, 1.0), 1.0, "incoming drops in full");
        assert_eq!(automix_mix_curve(8, 0.9, 0, 1.0), 0.0);
        assert_eq!(automix_mix_curve(8, 0.7, 3, 1.0), 0.0);
        assert_eq!(automix_mix_curve(8, 0.9, 3, 1.0), 1.0);
        assert_eq!(automix_mix_curve(8, 0.7, 2, 1.0), 1.0);
        assert_eq!(automix_mix_curve(8, 0.9, 2, 1.0), 0.0);
        assert!(automix_mix_curve(8, 0.8, 4, 1.0) > automix_mix_curve(8, 0.2, 4, 1.0));
        // Every new preset/channel stays in range at full and half
        // intensity, with correct endpoints.
        for preset in [6, 7, 8] {
            for channel in 0..=4 {
                for step in 0..=20 {
                    for intensity in [1.0f32, 0.5] {
                        let v = automix_mix_curve(
                            preset, step as f32 / 20.0, channel, intensity);
                        assert!((0.0..=1.0).contains(&v),
                            "preset {preset} ch {channel} v {v}");
                    }
                }
            }
        }

        // Planner: explicit new presets are kept with their lengths.
        // Calm near-identical pair (120 BPM, 8A -> 8A, energy ~0.4).
        let calm = |preset: i32, bars: i32| {
            automix_plan_transition(
                120.0, 0.0, 8, 0, 0.40, 170.0, 180.0,
                121.0, 0.0, 8, 0, 0.42, 16.0, preset, bars)
        };
        let blend = calm(6, 0);
        assert_eq!(blend[6], 6.0, "explicit Blend kept");
        assert_eq!(blend[3], 64.0, "great match blends 16 bars: {}", blend[3]);
        let sweep = calm(7, 0);
        assert_eq!(sweep[6], 7.0, "explicit FilterSweep kept");
        assert!((16.0..=32.0).contains(&sweep[3]),
            "FilterSweep is 4-8 bars: {}", sweep[3]);
        let drop = calm(8, 0);
        assert_eq!(drop[6], 8.0, "explicit DropCut kept");
        assert_eq!(drop[3], 8.0, "DropCut defaults to 2 bars");
        assert_eq!(calm(8, 4)[3], 16.0, "explicit bars beat DropCut default");
        // Auto picks Blend for the calm compatible pair...
        assert_eq!(calm(0, 0)[6], 6.0, "Auto blends a calm great match");
        // ...but never DropCut, whatever the pair looks like.
        for (ea, eb, bpm_b, cam_b) in [
            (0.4f32, 0.42f32, 121.0f32, 8i32),
            (0.9, 0.9, 122.0, 8),
            (0.9, 0.1, 170.0, 2),
            (0.2, 0.9, 124.0, 9),
            (0.6, 0.6, 118.0, 7),
        ] {
            let auto = automix_plan_transition(
                120.0, 0.0, 8, 0, ea, 170.0, 180.0,
                bpm_b, 0.0, cam_b, 0, eb, 16.0, 0, 0);
            assert_ne!(auto[6], 8.0, "Auto never picks DropCut");
        }
        // Energetic compatible pair still gets BassSwap from Auto.
        let energetic = automix_plan_transition(
            120.0, 0.0, 8, 0, 0.7, 170.0, 180.0,
            122.0, 0.0, 8, 0, 0.72, 16.0, 0, 0);
        assert_eq!(energetic[6], 3.0, "Auto bass-swaps energetic matches");
        // Explicit DropCut on a weak pair still cuts in 2 bars.
        let weak_drop = automix_plan_transition(
            120.0, 0.0, 8, 0, 0.9, 170.0, 180.0,
            170.0, 0.0, 2, 1, 0.1, 8.0, 8, 0);
        assert_eq!(weak_drop[6], 8.0);
        assert_eq!(weak_drop[3], 8.0);
    }

    #[test]
    fn automix_smart_order_greedy() {
        // [bpm, camelotNumber, camelotLetter, energy] per track.
        let features = [
            120.0, 8.0, 0.0, 0.7, // 0: start, 8A
            121.0, 8.0, 0.0, 0.7, // 1: near-identical, best next
            90.0, 2.0, 1.0, 0.2, // 2: far away
            0.0, 0.0, 0.0, 0.0, // 3: unanalyzed
            122.0, 9.0, 0.0, 0.65, // 4: compatible neighbour
        ];
        let order = automix_smart_order(&features, 0);
        assert_eq!(order.len(), 5);
        assert_eq!(order[0], 0, "starts at startIndex");
        assert_eq!(order[4], 3, "unanalyzed goes last");
        let pos = |track: i32| order.iter().position(|&i| i == track).unwrap();
        assert!(pos(1) < pos(2), "compatible before distant: {order:?}");
        assert!(pos(4) < pos(2), "neighbour before distant: {order:?}");
        // A different start is honored; empty input stays empty.
        assert_eq!(automix_smart_order(&features, 2)[0], 2);
        assert!(automix_smart_order(&[], 0).is_empty());
    }

    #[test]
    fn mixed_playlist_order_improves_average_and_keeps_everyone() {
        // [bpm, camelotNumber, camelotLetter, energy] per track: a
        // compatible 8A/9A cluster, one distant track and one
        // unanalyzed track, scrambled so the original order mixes badly.
        let features = [
            120.0, 8.0, 0.0, 0.70, // 0: start, 8A
            170.0, 2.0, 1.0, 0.10, // 1: distant
            121.0, 8.0, 0.0, 0.70, // 2: near-identical to 0
            0.0, 0.0, 0.0, 0.0, // 3: unanalyzed
            122.0, 9.0, 0.0, 0.65, // 4: compatible neighbour
            123.0, 9.0, 0.0, 0.60, // 5: compatible neighbour
        ];
        let original: Vec<i32> = (0..6).collect();
        let before = mixed_playlist_average(&features, &original);
        let order = mixed_playlist_order(&features, 0);
        assert_eq!(order.len(), 6, "nobody is dropped: {order:?}");
        assert_eq!(order[0], 0, "first track stays first");
        assert!(order.contains(&3), "unanalyzed track stays: {order:?}");
        let mut sorted = order.clone();
        sorted.sort_unstable();
        assert_eq!(sorted, original, "order is a permutation");
        let after = mixed_playlist_average(&features, &order);
        assert!(after > before + 5.0,
            "average improves {before} -> {after} via {order:?}");
        // A chosen start is honored; empty/single inputs stay sane.
        assert_eq!(mixed_playlist_order(&features, 4)[0], 4);
        assert!(mixed_playlist_order(&[], 0).is_empty());
        assert_eq!(mixed_playlist_average(&features, &[0]), -1.0);
        assert_eq!(mixed_playlist_average(&[], &[]), -1.0);
    }

    #[test]
    fn mixed_playlist_average_counts_unanalyzed_as_neutral() {
        let features = [
            120.0, 8.0, 0.0, 0.7,
            0.0, 0.0, 0.0, 0.0, // unanalyzed
            120.0, 8.0, 0.0, 0.7,
        ];
        // Both pairs touch the unanalyzed track: neutral 45 each.
        assert_eq!(mixed_playlist_average(&features, &[0, 1, 2]), 45.0);
        // The analyzed pair alone scores near-perfect.
        assert!(mixed_playlist_average(&features, &[0, 2]) > 95.0);
    }

    #[test]
    fn automix_plan_transition_rules() {
        // Confident match: 120 -> 124 BPM, 8A -> 9A.
        let plan = automix_plan_transition(
            120.0, 0.1, 8, 0, 0.7, 170.0, 180.0, // A
            124.0, 0.05, 9, 0, 0.72, 16.0, // B
            0, 0,
        );
        let (score, exit, entry, beats, secs, ratio, _preset) =
            (plan[0], plan[1], plan[2], plan[3], plan[4], plan[5], plan[6]);
        assert!(score > 75.0, "score {score}");
        assert!(exit < 170.0, "exit {exit} must start before outro");
        // Exit sits on a 16-beat phrase boundary of A (8 s at 120 BPM).
        let phrases = (exit - 0.1) / 8.0;
        assert!((phrases - phrases.round()).abs() < 1e-4, "exit {exit}");
        assert!(exit + secs <= 180.0, "transition fits inside A");
        assert!(entry >= 0.0 && entry <= 16.0, "entry {entry}");
        assert!(beats >= 16.0, "confident match blends long: {beats}");
        assert!((0.94..=1.06).contains(&ratio), "ratio {ratio}");
        assert!((ratio - 120.0 / 124.0).abs() < 1e-6);

        // Tempo ratio is clamped to ±6% even for a big gap.
        let clamped = automix_plan_transition(
            120.0, 0.0, 8, 0, 0.7, 170.0, 180.0, 150.0, 0.0, 8, 0, 0.7, 8.0, 1, 0,
        );
        assert_eq!(clamped[5], 0.94);

        // Weak match: short 4-beat transition.
        let weak = automix_plan_transition(
            120.0, 0.1, 8, 0, 0.9, 170.0, 180.0, 170.0, 0.0, 2, 1, 0.1, 8.0, 0, 0,
        );
        assert!(weak[0] < 35.0, "weak score {}", weak[0]);
        assert_eq!(weak[3], 4.0, "weak match gets 4 beats");

        // Explicit bars override is honored (8 bars = 32 beats).
        let overridden = automix_plan_transition(
            120.0, 0.1, 8, 0, 0.7, 170.0, 180.0, 121.0, 0.0, 8, 0, 0.7, 8.0, 1, 8,
        );
        assert_eq!(overridden[3], 32.0);
        assert_eq!(overridden[6], 1.0, "chosen preset is kept");

        // Missing bpm: documented fallback fade.
        let fallback = automix_plan_transition(
            0.0, 0.0, 0, 0, 0.5, 170.0, 180.0, 120.0, 0.0, 8, 0, 0.7, 8.0, 0, 0,
        );
        assert_eq!(fallback[0], -1.0);
        assert_eq!(fallback[1], 174.0);
        assert_eq!(fallback[2], 0.0);
        assert_eq!(fallback[4], 6.0);
    }
    #[test]
    fn automix_band_peaks_and_custom_curve() {
        // Low sine: low band dominates; high sine: high band dominates.
        let sr = 11025;
        let tone = |freq: f32| -> Vec<f32> {
            (0..sr * 8)
                .map(|i| (2.0 * std::f32::consts::PI * freq * i as f32 / sr as f32).sin() * 0.8)
                .collect()
        };
        let low = automix_analyze(&tone(80.0), sr);
        assert_eq!(low.len(), 812);
        let band_mean = |v: &[f32], b: usize| {
            v[212 + b * 200..212 + (b + 1) * 200].iter().sum::<f32>() / 200.0
        };
        // Bands are per-band normalized, so compare shape: a pure tone
        // is steady, its own band sits near 1 across buckets.
        assert!(band_mean(&low, 0) > 0.8, "low {}", band_mean(&low, 0));
        let high = automix_analyze(&tone(4000.0), sr);
        assert!(band_mean(&high, 2) > 0.8, "high {}", band_mean(&high, 2));
        // Custom curve honors endpoints and dragged points.
        let pts = [1.0f32, 0.8, 0.2, 0.1, 0.0];
        assert_eq!(automix_custom_curve(&pts, 0.0), 1.0);
        assert_eq!(automix_custom_curve(&pts, 1.0), 0.0);
        assert!((automix_custom_curve(&pts, 0.5) - 0.2).abs() < 1e-6);
        assert!((automix_custom_curve(&pts, 0.25) - 0.8).abs() < 1e-6);
        assert!(automix_custom_curve(&pts, 0.375) < 0.8);
        assert_eq!(automix_custom_curve(&[], 0.3), 0.3);
    }

    #[test]
    fn lrc_parses_stamps_offset_and_repeats() {
        let text = "\u{feff}[ti:Demo]\r\n[ar:Someone]\r\n[offset:+500]\r\n\
            [00:10.00][00:40.00]chorus line\r\n\
            [00:05.50]first line\r\n\
            [01:02.345]later\r\n\
            [00:20]no fraction\r\n\
            [00:30.00]\r\n\
            plain text without a stamp\r\n\
            [length:03:30]metadata, not a lyric\r\n";
        let lines = parse_lrc(text);
        let got: Vec<(i64, &str)> = lines
            .iter()
            .map(|l| (l.time_ms, l.text.as_str()))
            .collect();
        assert_eq!(
            got,
            vec![
                (5_000, "first line"),   // 5.50s minus 500ms offset
                (9_500, "chorus line"),  // repeated stamp, first use
                (19_500, "no fraction"),
                (29_500, ""),            // instrumental marker kept
                (39_500, "chorus line"), // repeated stamp, second use
                (61_845, "later"),
            ]
        );
    }

    #[test]
    fn lrc_negative_offset_and_edge_cases() {
        // Negative offset delays lines; stamps clamp at zero.
        let lines = parse_lrc("[offset:-250]\n[00:01.00]a\n[00:00.10]b\n");
        assert_eq!(lines[0].time_ms, 350);
        assert_eq!(lines[1].time_ms, 1_250);
        let clamped = parse_lrc("[offset:+9000]\n[00:01.00]a\n");
        assert_eq!(clamped[0].time_ms, 0);
        // Hour stamps, comma fraction, junk stamps rejected.
        let lines = parse_lrc("[01:02:03,5]hour\n[12:99.00]junk\n[ab:cd]junk\n");
        assert_eq!(lines.len(), 1);
        assert_eq!(lines[0].time_ms, 3_723_500);
        // Unsynced plain text and empty input parse to nothing.
        assert!(parse_lrc("just words\nmore words").is_empty());
        assert!(parse_lrc("").is_empty());
    }

    #[test]
    fn lrc_active_index_boundaries() {
        let times = [5_000i64, 9_500, 19_500, 29_500];
        assert_eq!(active_lyric_index(&times, 0), -1);
        assert_eq!(active_lyric_index(&times, 4_999), -1);
        assert_eq!(active_lyric_index(&times, 5_000), 0);
        assert_eq!(active_lyric_index(&times, 19_499), 1);
        assert_eq!(active_lyric_index(&times, 19_500), 2);
        assert_eq!(active_lyric_index(&times, 999_999), 3);
        assert_eq!(active_lyric_index(&[], 1_000), -1);
    }


    #[test]
    fn replay_bars_and_streak() {
        // Silence and empty input stay flat.
        assert_eq!(replay_bars(&[]), Vec::<i32>::new());
        assert_eq!(replay_bars(&[0, 0, 0]), vec![0, 0, 0]);
        // Max day is full height, silent day flat, short day visible
        // but clearly shorter (sqrt scale: 25 vs 100 -> half height).
        let bars = replay_bars(&[100, 0, 25, 1]);
        assert_eq!(bars[0], 1000);
        assert_eq!(bars[1], 0);
        assert_eq!(bars[2], 500);
        assert!(bars[3] >= 90 && bars[3] < 200);
        // Streak: run ending today.
        assert_eq!(listening_streak(&[0, 5, 5, 5]), 3);
        // Quiet today keeps yesterday's streak alive.
        assert_eq!(listening_streak(&[5, 5, 0]), 2);
        // A gap two days ago ends it; all-silent is zero.
        assert_eq!(listening_streak(&[5, 0, 5]), 1);
        assert_eq!(listening_streak(&[0, 0]), 0);
        assert_eq!(listening_streak(&[]), 0);
    }

    #[test]
    fn smart_mix_daily_prefers_taste_and_is_daily_stable() {
        // 4 tracks, same key/tempo; track 2 is the heavy favorite.
        let features = vec![
            120.0, 8.0, 1.0, 0.5,
            121.0, 8.0, 1.0, 0.5,
            119.0, 8.0, 1.0, 0.5,
            122.0, 8.0, 1.0, 0.5,
        ];
        let signals = vec![
            0.0, 0.0, 0.0, 0.0,
            1.0, 0.0, 0.0, 0.0,
            25.0, 1.0, 0.5, 0.0,
            2.0, 0.0, 0.0, 0.0,
        ];
        let order = smart_mix(&features, &signals, 0, -1, 4, 20261229);
        assert_eq!(order.len(), 4);
        assert_eq!(order[0], 2, "favorite heavy rotation leads");
        // Same day seed -> same mix; limit respected.
        assert_eq!(order, smart_mix(&features, &signals, 0, -1, 4, 20261229));
        assert_eq!(smart_mix(&features, &signals, 0, -1, 2, 7).len(), 2);
    }

    #[test]
    fn smart_mix_more_like_this_starts_at_seed_and_matches_key() {
        // Seed 0 (120 BPM 8B); 1 is compatible, 2 clashes, 3 unanalyzed.
        let features = vec![
            120.0, 8.0, 1.0, 0.5,
            121.0, 8.0, 1.0, 0.52,
            90.0, 2.0, 0.0, 0.9,
            0.0, 0.0, 0.0, 0.0,
        ];
        let signals = vec![0.0; 16];
        let order = smart_mix(&features, &signals, 1, 0, 4, 1);
        assert_eq!(order[0], 0);
        assert_eq!(order[1], 1, "compatible neighbour comes next");
        assert_eq!(order.len(), 4);
    }

    #[test]
    fn smart_mix_rediscover_and_energy() {
        let features = vec![
            140.0, 8.0, 1.0, 0.95, // energetic, never played
            80.0, 8.0, 0.0, 0.15,  // chill, loved long ago
            125.0, 8.0, 1.0, 0.6,  // played just now
        ];
        let signals = vec![
            0.0, 0.0, 0.0, 0.0,
            12.0, 1.0, 0.0, 0.0,
            12.0, 1.0, 1.0, 0.0,
        ];
        let rediscover = smart_mix(&features, &signals, 2, -1, 3, 5);
        assert_eq!(rediscover[0], 1, "forgotten favorite first");
        assert!(!rediscover.contains(&0), "never-played excluded");
        let energy = smart_mix(&features, &signals, 3, -1, 3, 5);
        assert_eq!(energy[0], 0, "highest energy leads");
        let chill = smart_mix(&features, &signals, 4, -1, 3, 5);
        assert_eq!(chill[0], 1, "lowest energy leads chill");
        assert!(smart_mix(&[], &[], 0, -1, 10, 1).is_empty());
    }

    #[test]
    fn reorder_target_moves_one_step() {
        assert_eq!(reorder_target(5, 2, -1), 1);
        assert_eq!(reorder_target(5, 2, 1), 3);
        assert_eq!(reorder_target(5, 2, 9), 3, "big delta still one step");
        assert_eq!(reorder_target(5, 0, -1), -1, "already first");
        assert_eq!(reorder_target(5, 4, 1), -1, "already last");
        assert_eq!(reorder_target(1, 0, 1), -1);
        assert_eq!(reorder_target(0, 0, 1), -1);
        assert_eq!(reorder_target(5, 5, 1), -1);
        assert_eq!(reorder_target(5, -1, 1), -1);
        assert_eq!(reorder_target(5, 2, 0), -1);
    }

    #[test]
    fn pinned_key_kind_classifies_all_kinds() {
        assert_eq!(pinned_key_kind("song:media:42"), 1, "id may hold colons");
        assert_eq!(pinned_key_kind("playlist:Road Trip"), 2);
        assert_eq!(pinned_key_kind("album:Greatest: Hits"), 3);
        assert_eq!(pinned_key_kind("artist:Neon Coast"), 4);
        assert_eq!(pinned_key_kind("folder:Road: Trips"), 5);
        assert_eq!(pinned_key_kind("folder:"), 0, "empty folder name");
        assert_eq!(pinned_key_kind("playlist:"), 0, "empty name");
        assert_eq!(pinned_key_kind("playlist:  "), 0, "blank name");
        assert_eq!(pinned_key_kind("genre:Rock"), 0, "unknown kind");
        assert_eq!(pinned_key_kind("no-colon"), 0);
        assert_eq!(pinned_key_kind(""), 0);
        assert_eq!(pinned_key_kind(":x"), 0);
    }

    #[test]
    fn widget_layout_tier_by_size() {
        assert_eq!(widget_layout_tier(180, 72), 0, "narrow is compact");
        assert_eq!(widget_layout_tier(249, 260), 0, "narrow wins over tall");
        assert_eq!(widget_layout_tier(250, 72), 1, "4x1 capsule");
        assert_eq!(widget_layout_tier(320, 110), 1);
        assert_eq!(widget_layout_tier(320, 169), 1, "just under large");
        assert_eq!(widget_layout_tier(320, 170), 2, "tall shows mixes");
        assert_eq!(widget_layout_tier(440, 280), 2);
        assert_eq!(widget_layout_tier(0, 0), 1, "unknown size is standard");
        assert_eq!(widget_layout_tier(0, 200), 2);
    }

    #[test]
    fn alarm_fade_gain_is_gentle() {
        assert_eq!(alarm_fade_gain(0.0), 0.0);
        assert_eq!(alarm_fade_gain(1.0), 1.0);
        assert_eq!(alarm_fade_gain(-1.0), 0.0);
        assert_eq!(alarm_fade_gain(2.0), 1.0);
        // Gentle start, steeper middle, soft landing; always rising.
        assert!(alarm_fade_gain(0.1) < 0.05);
        assert!((alarm_fade_gain(0.5) - 0.5).abs() < 1e-6);
        assert!(alarm_fade_gain(0.9) > 0.95);
        let mut prev = 0.0f32;
        for i in 0..=20 {
            let g = alarm_fade_gain(i as f32 / 20.0);
            assert!(g >= prev, "monotonic at {i}");
            prev = g;
        }
    }

    #[test]
    fn search_filter_bpm_and_key() {
        // No filter matches everything, analyzed or not.
        assert!(search_filter_match(0.0, 0, 0, 0.0, 0.0, 0, -1));
        assert!(search_filter_match(128.0, 8, 0, 0.0, 0.0, 0, -1));
        // BPM band 120..140: inside passes, edges and outside fail,
        // unanalyzed never matches an active band.
        assert!(search_filter_match(128.0, 8, 0, 120.0, 139.999, 0, -1));
        assert!(search_filter_match(120.0, 8, 0, 120.0, 139.999, 0, -1));
        assert!(!search_filter_match(140.0, 8, 0, 120.0, 139.999, 0, -1));
        assert!(!search_filter_match(119.0, 8, 0, 120.0, 139.999, 0, -1));
        assert!(!search_filter_match(0.0, 0, 0, 120.0, 139.999, 0, -1));
        // Open-ended bands.
        assert!(search_filter_match(95.0, 8, 0, 0.0, 99.999, 0, -1));
        assert!(!search_filter_match(100.0, 8, 0, 0.0, 99.999, 0, -1));
        assert!(search_filter_match(150.0, 8, 0, 140.0, 0.0, 0, -1));
        // Key: exact Camelot, letter-only (minor/major), unknown key.
        assert!(search_filter_match(128.0, 8, 0, 0.0, 0.0, 8, 0));
        assert!(!search_filter_match(128.0, 8, 1, 0.0, 0.0, 8, 0));
        assert!(!search_filter_match(128.0, 9, 0, 0.0, 0.0, 8, 0));
        assert!(search_filter_match(128.0, 3, 0, 0.0, 0.0, 0, 0));
        assert!(!search_filter_match(128.0, 3, 1, 0.0, 0.0, 0, 0));
        assert!(!search_filter_match(128.0, 0, 0, 0.0, 0.0, 0, 0));
        // Combined BPM + key must both pass (mix-ready results).
        assert!(search_filter_match(128.0, 8, 0, 120.0, 139.999, 8, 0));
        assert!(!search_filter_match(110.0, 8, 0, 120.0, 139.999, 8, 0));
    }

    #[test]
    fn search_score_ranking() {
        // Title prefix > title substring > artist > album.
        let title_prefix = search_score(1, 1, 0, false, false);
        let title_sub = search_score(1, 0, 0, false, false);
        let artist = search_score(2, 2, 0, false, false);
        let album = search_score(4, 4, 0, false, false);
        assert!(title_prefix > title_sub);
        assert!(title_sub > artist);
        assert!(artist > album);
        assert!(album > 0);
        // Taste breaks ties but never beats a better text match.
        assert!(search_score(1, 0, 0, true, true)
            > search_score(1, 0, 0, false, false));
        assert!(search_score(4, 0, 999, true, true) < title_sub);
        // No match at all scores only taste; plays are capped.
        assert_eq!(search_score(0, 0, 0, false, false), 0);
        assert_eq!(search_score(0, 0, 999, false, false), 20);
    }
}
