# R&R (Android)

R&R reads text aloud, offline, on your phone. It runs the Kokoro voice model on the device with sherpa-onnx. The app has no INTERNET permission.

## Licence

Copyright 2026 MTs0ra. All source code in this repository is free software under the GNU General Public License, version 3 or (at your option) any later version. See `LICENSE`. There is no warranty.

- **Covered (GPL-3.0-or-later):** the source code, including the artwork that is drawn in code (`Sprites.kt`, `BootView.kt`, `CloseFx.kt`, `SceneView.kt`, `Tutorial.kt`, `ReadingRenderer.kt`).
- **Not part of this release:** the painted scene images and the launcher icon. Grey placeholders with the same names stand in for them, so the project still builds. Do not expect the original pictures here.
- **Not licensed:** the name "R&R" and the R&R logo. If you distribute a modified version, use your own name, icon and application ID (not `com.mts0ra.rnr`).

## Build

You need JDK 17 or newer, Android SDK platform 37 and build-tools 36.0.0.

1. Put the model files in `kokoro_pack/src/main/assets/kokoro-multi-lang-v1_0/` (next to the tracked `tokens.txt` and `LICENSE`). They are git-ignored.
2. Run `./gradlew bundleRelease` (`gradlew.bat` on Windows). The result is an unsigned `app/build/outputs/bundle/release/app-release.aab`. Sign it yourself.

The model lives in an install-time asset pack, so a plain APK has no model. Install the bundle with `bundletool`.

## Model files

| File | sha256 |
|---|---|
| `model.onnx` (325,534,862 bytes) | `a0986d39118221f730dd3322900071075bab81b9b71cf44ef67617066f62409f` |
| `voices.bin` | `1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29` |

- `voices.bin`: from the sherpa-onnx package `kokoro-multi-lang-v1_0.tar.bz2` (release page https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models).
- `kokoro-v1.0.onnx`: https://github.com/thewh1teagle/kokoro-onnx/releases/tag/model-files-v1.0 (sha256 of the copy used: `7d5df8ecf7d4b1878015a32686053fd0eebe2bc377234608764cc0ef3636a6c5`).
- `model.onnx` is `kokoro-v1.0.onnx` with the metadata of the sherpa-onnx package's own `model.onnx` copied in (sha256 of that file: `b40f62b166ac8164b0627ef48a0b358eda0985e272fb03ef5252e7206305da11`). Make it with:

```
pip install onnx
python tools/mkmeta.py path/to/kokoro-v1.0.onnx path/to/kokoro-multi-lang-v1_0/model.onnx path/to/new/model.onnx
```

The third path must be a new file. Compare its sha256 with the table above, then copy it to the folder in step 1 under the name `model.onnx`.

## Libraries

| Library | Version | Source commit | Licence |
|---|---|---|---|
| sherpa-onnx (`libsherpa-onnx-jni.so`, `Tts.kt`) | 1.13.6, tag `v1.13.6` of https://github.com/k2-fsa/sherpa-onnx | `1cb484af5e69d3c7803c1eb0b3b5ab8041e0e911` | Apache-2.0 |
| espeak-ng (inside the sherpa-onnx library; also the `espeak-ng-data` subset) | the version in `csukuangfj/espeak-ng` | `ed530aa113046142eb5115cf2fc9157854d0ffe1` | GPL-3.0-or-later |
| piper-phonemize (inside the sherpa-onnx library) | n/a | `f3ff95afc03640bc1399e113e83361192a2fafb4` (`csukuangfj/piper-phonemize`) | MIT |
| ONNX Runtime (`libonnxruntime.so`) | 1.27.1 | tag `v1.27.1` of https://github.com/microsoft/onnxruntime | MIT |
| Kokoro model and voices | kokoro-multi-lang-v1_0 | | Apache-2.0 |
| Selawik font | version not recorded | https://github.com/microsoft/Selawik | SIL OFL 1.1 |

The two `.so` files are the official arm64-v8a binaries of sherpa-onnx v1.13.6, unmodified. The tag commit, the espeak-ng and piper-phonemize commits and the ONNX Runtime version (1.27.1) were checked against the sherpa-onnx v1.13.6 sources. The two hashes below are of the files in this repository and have not been compared with the upstream release archive:

- `libsherpa-onnx-jni.so` sha256 `bb7943f0b4655254e11176837c41e8a4127e06fbde60ddf4fce0e82839f1a206`
- `libonnxruntime.so` sha256 `dc5e4c172b1be9e530c6a62ad8f1be3e0a911cabdee6195abf28dab72477e194`

Licence texts are in `app/src/main/assets/licences/` and in the app (Settings, Licences).
