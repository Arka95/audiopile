[Back to audiopile](../../README.md)

# Equalizer research and design proposal

Status: partly implemented. Done: in-app DSP chain (preamp, parametric bands, tone,
loudness, stereo, limiter), presets, AutoEQ import, per-output profiles. Still proposed:
ReplayGain, dynamic EQ, device volume compensation, matched (cramping-free) filters,
per-channel/Mid-Side bands and selectable pass-filter slopes.

## 1. How mobile equalizers work

| Approach | How it works | Strengths | Limits | Used by |
|---|---|---|---|---|
| `android.media.audiofx.Equalizer` | System effect attached to an audio session; vendor decides bands (usually 5) | Trivial, zero latency | Fixed bands/Q, ±15 dB, quality varies per OEM | Most basic players |
| `DynamicsProcessing` (API 28+) | System effect: pre-EQ (up to ~128 bands), multiband compressor, post-EQ, limiter per channel | No DSP code, low battery, built-in limiter/MBC | Band-cutoff EQ (not true parametric Q), one instance per session, conflicts with other EQ apps | Wavelet, Equalizer314, Poweramp EQ (system mode) |
| In-app DSP (`AudioProcessor` in Media3) | Our own biquad/FIR code processes PCM before `AudioTrack` | Any filter, exact Q/shelves, 64-bit precision, per-output profiles, no conflicts | We own the CPU, latency and correctness | Poweramp player, Neutron, USB Audio Player Pro |
| Root/system DSP (ViPER, JamesDSP) | Replaces the system effect chain | System-wide, convolution | Root, not Play-Store friendly | Enthusiasts |

Recommendation: **in-app DSP via a Media3 `AudioProcessor`**, with `DynamicsProcessing` as an optional fallback. Audiopile already uses `media3-exoplayer` 1.5.1 in `PlaybackService`, so a custom processor can be injected with `DefaultRenderersFactory.buildAudioSink` → `DefaultAudioSink.Builder.setAudioProcessors(...)`.

## 2. What makes Poweramp-class EQ sound good

| Technique | Why it matters |
|---|---|
| True parametric biquads (RBJ Audio EQ Cookbook) | Exact frequency, gain and Q per band; peaking, low/high shelf, low/high pass, notch, band-pass |
| Cramping-free design (Vicanek, "Matched Second Order Digital Filters") | Standard bilinear filters warp near Nyquist; matched design keeps 10–20 kHz bands accurate at 44.1/48 kHz |
| 64-bit float processing internally | Avoids noise and limit cycles in low-frequency, high-Q biquads |
| Preamp + automatic headroom | Boosts clip. Auto-preamp = −(max positive gain of the summed curve) keeps output clean |
| DVC (Direct Volume Control) | Volume applied inside DSP so boosts use the full digital range instead of system volume stages |
| Look-ahead true-peak limiter | Catches remaining overs without audible pumping (ITU-R BS.1770 true-peak) |
| Smooth parameter changes | Interpolate coefficients over ~20 ms to prevent zipper noise while dragging sliders |
| Per-output profiles | Wired, Bluetooth device, USB DAC and speaker each get their own preset automatically |
| AutoEQ headphone presets | Measured headphone response corrected toward a target (Harman over-ear 2018 / in-ear 2019) |

## 3. Current research worth adopting

| Topic | Finding | Use in Audiopile |
|---|---|---|
| Harman target curves (Olive, Welti et al.) | Listeners prefer a neutral response with a bass shelf (~+6 dB below 105 Hz) and gentle treble tilt | "Harman" correction target for AutoEQ presets |
| Newer targets (IEF Preference 2025, JM-1 tilt −1 dB/oct) | Community refinements of Harman for IEMs | Selectable alternative targets |
| AutoEQ (jaakkopasanen/AutoEq) | Fits ≤10 parametric filters to measurement-vs-target, Q capped around 5 | Import AutoEQ `ParametricEQ.txt` files directly |
| Equal-loudness contours (ISO 226:2023) | Bass and extreme treble are perceived quieter at low volume | Loudness compensation that scales with volume |
| Dynamic EQ / differentiable DEQ (Diff-DEQ, IEEE 2025) | Band gain driven by that band's level, not fixed | Dynamic bass boost that backs off on already-loud bass; sibilance control |
| Crossfeed (Bauer, bs2b) | Reduces unnatural hard-panned stereo on headphones | Optional headphone crossfeed |
| Loudness normalization (ReplayGain 2 / EBU R128) | Prevents level jumps and clipping between tracks | Feed track gain into the preamp stage |

## 4. Proposed DSP chain

| Step | Input | Processing | Output |
|---|---|---|---|
| 1. Normalize | Decoded PCM | ReplayGain / R128 track or album gain | Level-matched PCM |
| 2. Preamp | Level-matched PCM | Manual or auto-headroom gain | Headroomed PCM |
| 3. Parametric EQ | Headroomed PCM | Up to 32 cascaded biquads, 64-bit, per channel or linked | Shaped PCM |
| 4. Tone + loudness | Shaped PCM | Bass/treble shelves; ISO 226 loudness scaled by volume | Tone-adjusted PCM |
| 5. Dynamic EQ (optional) | Tone-adjusted PCM | Level-dependent band gain | Controlled PCM |
| 6. Stereo | Controlled PCM | Balance, width, crossfeed, mono | Stereo-processed PCM |
| 7. Volume (DVC) | Stereo-processed PCM | In-DSP volume | Final-level PCM |
| 8. Limiter | Final-level PCM | Look-ahead true-peak limiter at −0.3 dBTP | Clip-free PCM to `AudioTrack` |

## 5. Fine-grained configuration

| Group | Setting | Range / options | Default |
|---|---|---|---|
| Mode | Graphic / Parametric | Graphic uses fixed ISO centres | Graphic 10 |
| Graphic bands | Band count | 5, 10, 15, 31 (ISO 1/3-octave) | 10 |
| Parametric band | Filter type | Peak, low shelf, high shelf, low pass, high pass, notch, band pass, all pass | Peak |
|  | Frequency | 20 Hz – 20 kHz, log slider + numeric entry | per band |
|  | Gain | −24 to +24 dB, 0.1 dB steps | 0 dB |
|  | Q / bandwidth | 0.1 – 10 (or octaves) | 1.0 peak, 0.707 shelf |
|  | Slope (pass filters) | 12 / 24 / 36 / 48 dB/oct | 12 |
|  | Channel | Both / Left / Right / Mid / Side | Both |
|  | Enabled | Toggle per band | On |
| Gain staging | Preamp | −24 to +12 dB, or Auto | Auto |
|  | Limiter | On/off, ceiling, release | On, −0.3 dBTP, 50 ms |
|  | DVC | On/off | On |
| Tone | Bass / treble | ±12 dB shelves, adjustable corner | 0 dB, 100 Hz / 10 kHz |
| Loudness | Loudness compensation | Off / ISO 226:2023, reference volume | Off |
| Dynamic EQ | Per-band threshold, ratio, attack, release | Advanced section | Off |
| Stereo | Balance, width (0–200 %), crossfeed, mono | | Centred, 100 %, off |
| Normalization | ReplayGain mode | Off / track / album / auto | Auto |
| Profiles | Bind preset to output | Speaker, wired, each Bluetooth device, USB DAC | Speaker → Flat |
| Engine | Processing precision | 32/64-bit float | 64-bit |
| Import/export | AutoEQ `ParametricEQ.txt`, Equalizer APO, JSON | | — |

## 6. Presets

10-band ISO graphic values in dB (31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz). Auto-preamp handles headroom.

| Preset | 31 | 62 | 125 | 250 | 500 | 1k | 2k | 4k | 8k | 16k | Use |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Flat | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | Reference |
| Harman-style | 5 | 5 | 3 | 0 | 0 | 0 | 0 | 1 | 0 | -1 | Preferred balance for most listeners |
| Bass boost (clean) | 6 | 5 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | Shelf shape, no midbass hump |
| Sub-bass rumble | 8 | 5 | 1 | -1 | 0 | 0 | 0 | 0 | 0 | 0 | EDM, hip-hop, cinematic |
| Warm / relaxed | 3 | 3 | 2 | 1 | 0 | -1 | -2 | -2 | -2 | -3 | Long sessions, bright headphones |
| Bright / detail | 0 | 0 | 0 | -1 | 0 | 1 | 2 | 3 | 3 | 2 | Dark headphones |
| V-shape | 5 | 4 | 2 | 0 | -2 | -2 | 0 | 2 | 4 | 4 | Pop, electronic |
| Vocal clarity | -2 | -2 | -1 | 0 | 2 | 3 | 3 | 2 | 0 | -1 | Podcasts, singer-songwriter |
| Acoustic / folk | 2 | 2 | 1 | 0 | 0 | 1 | 2 | 2 | 1 | 1 | Guitar body and string detail |
| Rock | 4 | 3 | 1 | -1 | -1 | 0 | 2 | 3 | 3 | 2 | Guitars forward, kick punch |
| Classical | 2 | 2 | 1 | 0 | 0 | 0 | 0 | 1 | 2 | 2 | Gentle loudness-style curve |
| Jazz | 3 | 2 | 1 | 1 | -1 | -1 | 0 | 1 | 2 | 2 | Upright bass and cymbal air |
| Late night | 3 | 2 | 1 | 0 | 0 | 0 | 0 | -1 | -2 | -3 | Low volume; pair with loudness |
| Phone speaker | -12 | -8 | -2 | 1 | 2 | 2 | 1 | 0 | -1 | -2 | Removes unreproducible bass |
| Car | 4 | 3 | 1 | -1 | -1 | 0 | 1 | 2 | 1 | 0 | Road-noise compensation |
| De-harsh | 0 | 0 | 0 | 0 | 0 | 0 | -1 | -3 | -2 | 0 | Tames 3–6 kHz fatigue |

Parametric building blocks:

| Preset | Filters |
|---|---|
| Harman bass shelf | Low shelf 105 Hz, +6 dB, Q 0.7 |
| Rumble filter | High pass 25 Hz, 24 dB/oct |
| Sibilance tamer | Peak 7 kHz, −4 dB, Q 3 (dynamic, threshold −30 dB) |
| Air | High shelf 12 kHz, +3 dB, Q 0.7 |
| Mud cut | Peak 300 Hz, −3 dB, Q 1.2 |

AutoEQ presets: import per-headphone `ParametricEQ.txt` for the user's actual headphones.

## 7. Implementation outline

| Module | Responsibility |
|---|---|
| `audio.dsp.BiquadDesigner` | Pure functions: filter type, sample rate, frequency, gain, Q → coefficients (RBJ and matched variants) |
| `audio.dsp.BiquadCascade` | Per-channel 64-bit transposed direct form II state and processing |
| `audio.dsp.Limiter`, `Crossfeed`, `LoudnessCurve` | Independent DSP stages |
| `audio.eq.EqualizerAudioProcessor` | Media3 `BaseAudioProcessor` running the chain, swapping coefficients atomically with smoothing |
| `audio.eq.EqPreset`, `EqProfileStore` | Preset model, JSON persistence, output-device bindings |
| `audio.eq.AutoEqImporter` | Parses AutoEQ / Equalizer APO text into `EqPreset` |
| `ui.equalizer.EqualizerActivity` | Response curve with draggable nodes, band list, presets, tone, limiter, profile selector |
| `PlaybackService` | Installs the processor in `DefaultAudioSink`; switches profiles on output-device change |

UI essentials: live frequency-response curve, draggable nodes (x = frequency, y = gain, pinch = Q), numeric entry per field, A/B bypass, clipping indicator, undo.

Testing: offline unit tests for coefficient magnitude responses, cascade stability at high Q/low frequency, limiter ceiling, and AutoEQ parsing using synthetic buffers.

## Sources

- Poweramp: https://powerampapp.com/
- Android approaches compared: https://github.com/bearinmindcat/Equalizer314/blob/main/docs/audio-processing-approaches.md
- RBJ Audio EQ Cookbook; Vicanek, "Matched Second Order Digital Filters"
- AutoEq: https://github.com/jaakkopasanen/AutoEq
- Harman headphone target research (Olive, Welti); ISO 226:2023; ITU-R BS.1770; EBU R128
- Diff-DEQ, IEEE 2025: https://ieeexplore.ieee.org/document/11226258/
