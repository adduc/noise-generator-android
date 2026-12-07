# Noise Generator for Android

An Android port of the [GTK desktop Noise Generator](https://github.com/adduc/noise-generator-gtk):
continuous background noise. Pick a noise color, or slide the tone between
deep and bright; an 11-band equalizer is tucked away for shaping it further.
Written in Kotlin with Jetpack Compose and Media3.

## Features

- **The classic noise colors**, each from its own dedicated generator that
  follows the color's ideal curve within ±0.4 dB from 20 Hz to 20 kHz:

  | Color  | Shape                                 | Sounds like                     |
  | ------ | ------------------------------------- | ------------------------------- |
  | White  | flat                                  | TV static, bright hiss          |
  | Pink   | −3 dB/octave                          | steady rain                     |
  | Brown  | −6 dB/octave                          | waterfall, strong wind, rumble  |
  | Blue   | +3 dB/octave                          | hissing spray                   |
  | Violet | +6 dB/octave                          | very high-pitched hiss          |
  | Grey   | inverse A-weighting                   | every band roughly equally loud |
  | Green  | band-pass on 500 Hz, two octaves wide | soft, mid-range wash            |

- **Tone slider** from deep to bright, in whole dB/octave steps. Brown,
  pink, white, blue and violet are points along it, and every step between
  them (like −4 dB/octave, between pink and brown) gets an exact generator
  too. For grey, green or a custom EQ it dims and sits at the nearest slope.
- **Custom equalizer** (collapsed by default): 11 octave bands from 16 Hz to
  16 kHz, ±36 dB each. It shows the nearest settings to what's playing;
  moving a band switches to the equalizer's own engine, starting from there.
  The 16 Hz band is a low shelf: it sets everything below 22 Hz.
- **Down to the bottom of hearing:** every sound follows its curve down to
  about 12 Hz (−0.5 dB), then rolls off steeply below 10 Hz.
- **Your own presets:** save the current sound (a color, a tone or a custom
  EQ) under a name, then rename or delete it while it's selected.
- **Constant loudness:** changing the sound changes its tone, not its
  volume. Only content you can hear (20 Hz and up) counts.
- **Plays in the background** with the screen off, with controls in the
  notification, on the lock screen and on Bluetooth/wired headsets.
  Next/Previous step through the presets.
- **Behaves around other audio:** pauses for phone calls and resumes after,
  lets the system duck it under notifications, stops when another media app
  starts, and pauses when headphones are unplugged.
- **Mix with other audio** (in the ⋮ menu): keep the noise playing under
  music or podcasts instead of pausing for them. In this mode the app doesn't
  hold audio focus, so it isn't told about phone calls either.
- **Sleep timer:** stop after 15 minutes to 2 hours, fading out over the last
  30 seconds.
- **Remembers your settings:** the sound, volume, selected preset and
  whether the equalizer is open. Settings and presets from older versions
  (ten bands from 31 Hz) are carried over, with the new 16 Hz band set to
  the old 31 Hz level.
- **No clicks or pops:** volume, play/pause and EQ changes fade over about
  20 ms, and switching sounds crossfades over about 40 ms.

## How it relates to the desktop app

The DSP is a port of the desktop app's: the same filter designs, the same
loudness normalization, and unit tests ported from the Rust tests. See the
desktop README's "How it works" for the design. The desktop's MPRIS
integration maps onto a Media3 `MediaSession`: the presets are presented as
a looping playlist, so standard skip controls step through them.

| Desktop (`src/`)   | Android (`app/src/main/java/com/adduc/noisegenerator/`) |
| ------------------ | ------------------------------------------------------ |
| `dsp.rs`           | `noise/Dsp.kt`                                         |
| `color.rs`         | `noise/Color.kt`                                       |
| `noise.rs`         | `noise/Noise.kt`                                       |
| `audio.rs` (cpal)  | `noise/NoiseRenderer.kt`, `noise/NoiseEngine.kt` (`AudioTrack`, float PCM) |
| `player.rs`        | `playback/NoiseController.kt`                          |
| `mpris.rs`         | `playback/NoisePlayer.kt`, `playback/NoiseService.kt`  |
| `user_presets.rs`  | `presets/PresetLibrary.kt` (JSON instead of INI)       |
| `settings.rs`      | `SharedPreferences` in `NoiseController`               |
| `main.rs` (GTK)    | `MainActivity.kt`, `ui/`                               |

Deliberate differences, all to save power:

- On desktop the audio stream runs forever and pause just fades the gain to
  zero. On Android the `AudioTrack` is stopped once the fade-out finishes,
  so a paused app doesn't keep the CPU and audio hardware awake.
- Audio is rendered in ~85 ms blocks, each filter section running over a
  whole block (the custom EQ runs each band's two sections in one loop).
- The desktop designs every generator before the stream starts. Here only
  the playing sound is designed up front, and the rest on a low-priority
  background thread; switching to one not yet designed waits for it, with
  the current sound still playing.

## Building

You need the Android SDK (set `sdk.dir` in `local.properties` or
`ANDROID_HOME`). Gradle downloads a JDK 21 toolchain if you don't have one.

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug         # install on a connected device or emulator
./gradlew testDebugUnitTest    # DSP and preset tests (JVM, no device needed)
./gradlew lintDebug
```

`./gradlew build` also builds `app/build/outputs/apk/release/app-release.apk`
(minified). It's signed with your debug key unless you create a
`keystore.properties` next to `settings.gradle.kts`:

```properties
storeFile=release.jks
storePassword=…
keyAlias=noise
keyPassword=…
```

Android only lets you install an update signed with the same key as the
installed app, so switching between the debug key and your own key means
uninstalling first (`adb uninstall com.adduc.noisegenerator`), which clears
your presets.

Requires Android 8.0 (API 26) or newer.

## License

GPL-3.0-or-later, like the desktop app. See [LICENSE](LICENSE).
