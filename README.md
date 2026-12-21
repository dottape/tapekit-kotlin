# TapeKit Kotlin

[Unstream](https://unstream.app/) developed and maintains this library for [DotTape](https://dottape.dev/). It works independently of the Unstream player.

An offline reader for a subset of [DotTape v0.1](https://dottape.dev/spec/v0.1/) on Android. Version 0.1.0 exposes metadata, side timing, signed 16-bit PCM samples and booklet artwork. The reader uses Android's JSON parser and requires an Android runtime.

## Add to an Android project

Check out [the source](https://github.com/dottape/tapekit-kotlin) at the version you reviewed. Copy [Tape.kt](src/main/java/dev/dottape/tapekit/Tape.kt) into your module under `src/main/java/dev/dottape/tapekit/` and retain the license. Alternatively, build the release AAR below and add it as a local library. Use one method per project.

Copy the full archive into private storage before reading. Run verification on a worker thread and handle exceptions for missing, corrupt and unsupported files. The archive is memory mapped. Keep the underlying file immutable while its tape or booklet pages are in use.

```kotlin
import dev.dottape.tapekit.Tape
import java.io.File

fun firstTrack(file: File): String? {
    val tape = Tape.read(file)
    return tape.sequence(0).firstOrNull()
}
```

[Inspect.kt](examples/Inspect.kt) lists both sides and the artwork descriptions. To read samples, call `tape.sample(side, frame, channel)` with a zero-based frame number of type `Long`. Use side 0 for A and 1 for B, channel 0 for left and 1 for right. Mono supplies both channels. The sample rate is `tape.sampleRate` Hz.

- `capacityMs` is the duration of one physical side. `programmeMs[side]` includes explicit silence and excludes unused space at the end.
- `sequence(side)` preserves repeated titles. `titleAt(side, ms)` returns null in silence and outside the side.
- `cover`, `labels` and `booklet` expose optional PNG data. Each page can carry text, a title and an alternative description. Reading a page image allocates a copy. Decode images at the size needed and handle decoding failures.
- `id` is the SHA-256 digest of the canonical manifest. A digest alone establishes neither authorship nor permission to distribute a recording.

## Supported input

- Two sides, A then B. Each has 15, 30 or 45 minutes of capacity and up to 4,096 items. Supported items are tracks, introductions and silence.
- Self-contained or illustrated v0.1 editions in STORE archives up to 256 MiB, with up to 256 entries and a manifest up to 1 MiB.
- Standard 44-byte WAV headers and 16-bit PCM at a single common rate from 8 to 48 kHz, mono or stereo.
- Illustrated editions need a cover and both labels. The reader checks PNG header dimensions and asset digests. Limits are 32 images, 4 million pixels and 8 MiB each, 32 MiB combined. Up to 32 optional editorial pages are displayed in addition to the jacket and labels.

The reader rejects unsupported profiles, portable v0.2, compressed audio, credits, policy, certification and signed editions. It provides no player, library management or rights enforcement. Only use recordings and art you have permission to use.

## Build and test

Use JDK 27, Gradle 9.9.4, Android SDK Platform 37.2 and Build Tools 37.0.0. Set `ANDROID_HOME` to the SDK location. The library targets Android API 30 and newer.

```sh
gradle assembleRelease assembleDebugAndroidTest lintDebug
```

The AAR is in `build/outputs/aar/`. The instrumentation test generates a synthetic stereo tape and checks sample values, silence, timing and malformed input. With a dedicated emulator connected, set `ANDROID_SERIAL` to its serial number and run the following.

```sh
adb install -r build/outputs/apk/androidTest/debug/*-debug-androidTest.apk
adb shell am instrument -w -r dev.dottape.tapekit.test/dev.dottape.tapekit.ReaderCheck
```

Look for `result=PASS` and `INSTRUMENTATION_CODE: -1`.

## License

[Apache License 2.0](LICENSE) covers the source code. Recordings, artwork and text supplied to the reader retain their own terms.
