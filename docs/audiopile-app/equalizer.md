# Equalizer

[App guide](README.md) | [Equalizer research](../research/equalizer.md)

The equalizer changes the sound of everything Audiopile plays.

## Use it

Open **Now Playing > Equalizer** and turn on **On**. **Help** in the menu explains each control with pictures.

| Section | What you can do |
|---|---|
| Curve | See the combined effect of all bands. Tap a point to select its band. Drag it sideways for frequency, or up and down for gain |
| Presets | Load a ready-made curve or one you saved (★) |
| Bands | Edit the band selected on the curve, or add more, up to 32. Each has a shape, frequency, gain and Q (how narrow it is), and its own switch |
| Gain | **Automatic volume** keeps music about as loud as it was before the equalizer, and sets the preamp and limiter for you. Turn it off to set **Preamp** and **Peak limiter** yourself |
| Tone | Adjust bass and treble, and add loudness for quiet listening |
| Stereo | Adjust balance and width, and blend left and right for headphones |
| Profiles | Keep separate settings for speaker, wired, Bluetooth and USB. Audiopile switches when the output changes |

### Presets

A preset replaces the bands and preamp. Tone, stereo and limiter settings stay.

For a headphone correction, choose **Import AutoEQ file** in the menu and open the `ParametricEQ.txt` file for your model from
[AutoEQ](https://github.com/jaakkopasanen/AutoEq).

### Ranges

| Control | Range |
|---|---|
| Band frequency | 10 Hz to 22 kHz |
| Band gain | -24 to +24 dB |
| Band Q | 0.1 to 12 |
| Preamp | -24 to +12 dB |
| Bass and treble | -12 to +12 dB |
| Loudness | 0 to 12 dB |
| Width | 0% (mono) to 200% |

## How it works

`PlaybackService` adds `EqualizerAudioProcessor` to the player, so the app processes the sound before Android receives it.

| Input | Step and responsibility | Output |
|---|---|---|
| Your changes | `EqualizerActivity` and `FrequencyResponseView` edit the bands and draw the curve | New `EqSettings` |
| `EqSettings` | `EqualizerController` chooses the profile of the current output and saves it as JSON (`EqJson`) in the app's preferences | Active settings |
| Active settings | `EqFilterPlan` turns bands, tone and loudness into filters and works out the automatic volume. The curve uses the same plan | Filter plan |
| Decoded audio, filter plan | `EqualizerAudioProcessor` applies preamp, filters, stereo and limiter, in that order | Processed audio |

- `EqSettings` and `EqBand` cannot be changed after creation and keep every value within its range. The audio thread can
  therefore read them without waiting, and makes a new plan only when the settings change.
- Automatic volume estimates how much louder the curve makes typical music (pink noise, weighted for hearing) and lowers the
  level by that amount. It never amplifies, and lets boosts go at most 6 dB over full scale, which the limiter then handles.
- The limiter reacts at once, holds for 30 ms and recovers over about 200 ms, so bass does not make the volume flutter.
- Filters are calculated in 64-bit precision. Level changes are smoothed to avoid clicks.
- `audio.dsp` holds the calculations, without Android code. `audio.eq` holds settings, presets and the processor.

### Change it

| To | Edit |
|---|---|
| Add a built-in preset | `EqPresets` |
| Add a filter shape | `FilterType` and `BiquadDesigner`, then the shape picker and Help |
| Change a control's layout | The layout and its picture `eq_help_*.webp`, which Help shows |

### Test it

`BiquadDesignerTest`, `EqModelTest` and `EqualizerAudioProcessorTest` check the filters, AutoEQ import, saved settings and
processed audio. They run with the app's [unit tests](../dev.readme.md#tests).
