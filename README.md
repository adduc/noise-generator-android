# Noise Generator for Android

An Android port of the [GTK desktop Noise Generator](https://github.com/adduc/noise-generator-gtk):
continuous background noise shaped with a 10-band equalizer, with one-click
presets for the classic noise colors. Written in Kotlin with Jetpack Compose
and Media3.

## Features

- **10-band octave equalizer** from 31 Hz to 16 kHz, ±30 dB per band.
- **Built-in presets** for the classic noise colors:

  | Preset | Slope         | Sounds like                     |
  | ------ | ------------- | ------------------------------- |
  | White  | flat          | TV static, bright hiss          |
  | Pink   | −3 dB/octave  | steady rain                     |
  | Brown  | −6 dB/octave  | waterfall, strong wind, rumble  |
  | Blue   | +3 dB/octave  | hissing spray                   |
  | Violet | +6 dB/octave  | very high-pitched hiss          |

- **Your own presets:** save the current EQ under a name, then rename or
  delete it while it's selected.
- **Constant loudness:** the equalizer changes the tone, not the volume.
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
- **Remembers your settings:** EQ, volume and the selected preset.
- **No clicks or pops:** volume, play/pause and EQ changes fade over about
  20 ms.

## How it relates to the desktop app

The DSP in `noise/Noise.kt` is a line-for-line port of the desktop app's
`noise.rs` (independent white noise per octave band, RBJ band-pass biquads,
RMS normalization), and its unit tests are ports of the Rust tests. The
desktop's MPRIS integration maps onto a Media3 `MediaSession`: the presets
are presented as a looping playlist, so standard skip controls step through
them.

| Desktop (`src/`)   | Android (`app/src/main/java/com/adduc/noisegenerator/`) |
| ------------------ | ------------------------------------------------------ |
| `noise.rs`         | `noise/Noise.kt`                                       |
| `audio.rs` (cpal)  | `noise/NoiseEngine.kt` (`AudioTrack`, float PCM)       |
| `player.rs`        | `playback/NoiseController.kt`                          |
| `mpris.rs`         | `playback/NoisePlayer.kt`, `playback/NoiseService.kt`  |
| `user_presets.rs`  | `presets/PresetLibrary.kt` (JSON instead of INI)       |
| `settings.rs`      | `SharedPreferences` in `NoiseController`               |
| `main.rs` (GTK)    | `MainActivity.kt`, `ui/`                               |

One deliberate difference: on desktop the audio stream runs forever and pause
just fades the gain to zero. On Android the `AudioTrack` is stopped once the
fade-out finishes, so a paused app doesn't keep the CPU and audio hardware
awake.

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
