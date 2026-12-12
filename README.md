<div align="center">

<img alt="Polyphemus" src="assets/banner.svg" width="100%">

**An end-to-end encrypted health app for Android.**

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white)](#building)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Rust](https://img.shields.io/badge/Rust-000000?logo=rust&logoColor=white)](https://www.rust-lang.org)

[How it stays private](#how-it-stays-private) |
[More than a photo](#more-than-a-photo) |
[Building](#building) |
[Related projects](#related-projects) |
[License](#license)

</div>

> [!CAUTION]
> Research use only: not a medical device, not clinically validated, and never to be used for treatment or insulin-dosing decisions.

Take a photo of your face. Polyphemus estimates your age and BMI and looks for signs of about forty
health conditions, from heart disease and diabetes to thyroid disorders and cancer.

Health apps that do this usually ask you to upload your face and trust whoever runs the server.
Polyphemus doesn't. The analysis is **end-to-end encrypted**: the server runs the model without
ever seeing your photo, your answers or your results.


## How it stays private

Polyphemus uses fully homomorphic encryption (CKKS), which lets a server compute on data it cannot
read.

1. Your phone turns the photo into numbers and encrypts them with a key that never leaves the phone.
2. The server runs the model on the encrypted numbers and gets an encrypted answer.
3. Your phone decrypts the answer. Nobody else can.

The photo itself never leaves the phone. The server learns only that a request was made: when, how
large, for which model, under which access code and from which network address.

Analysis is off until you turn it on, and needs an access code for the analysis server. See
[`docs/ANALYZE.md`](docs/ANALYZE.md) for exactly what is sent.


## More than a photo

- **Eye, retina, skin and tongue photos** go to specialist models, encrypted the same way.
- **Your health log in one place:** weight, blood pressure, heart rate, sleep, medications, meals
  and steps, kept on the phone. Backups can be encrypted with a passphrase, and the app can be
  locked with your fingerprint or screen lock.
- **Continuous glucose monitors:** reads up to four sensors at once, directly over Bluetooth:
  AiDEX X / LinX, Anytime CT5 and Libre 3.
- **Glucose forecasts on the phone:** a model running on the device predicts the next two hours,
  with an uncertainty band. You can load your own models from
  [polyphemus-ai](https://github.com/0xdeadf1sh/polyphemus-ai).
- **On your desktop:** glucose and forecasts appear on a KDE Plasma wallpaper through
  [polyphemus-kde](https://github.com/0xdeadf1sh/polyphemus-kde), over an encrypted Bluetooth link.
- **You decide what leaves the phone.** Every connection to the outside, from Nightscout to map
  tiles, has its own switch, and **Offline** takes the app off the network at once.


## Building

Android 12+, arm64 or x86_64, sideloaded.

| Requirement | Version |
| --- | --- |
| Android SDK | 36, with the NDK |
| JDK | 21 |
| Rust | targets `aarch64-linux-android` and `x86_64-linux-android` |
| [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk) | on `PATH` |
| OpenFHE | 1.6.1, built by the script below |

```sh
scripts/build-openfhe-android.sh
./gradlew :app:assemblePublicRelease
```

On Xiaomi HyperOS / MIUI, allow Autostart, set battery to **No restrictions**, and lock the app in
Recents, or the system will stop it in the background.


## Related projects

| Project | Role |
| --- | --- |
| [polyphemus-kde](https://github.com/0xdeadf1sh/polyphemus-kde) | Shows the phone's glucose and forecasts on a KDE Plasma desktop. |
| [polyphemus-ai](https://github.com/0xdeadf1sh/polyphemus-ai) | Trains the glucose forecasting models. |
| [polyphemus-sim](https://github.com/0xdeadf1sh/polyphemus-sim) | Simulates the patients those models first learn from. |


## License

MIT, (c) 2026 [0xdeadf1sh](https://github.com/0xdeadf1sh). See [LICENSE](LICENSE).

The twin's heart, brain, blood vessels and spinal cord are derived from BodyParts3D, (c) The Database
Center for Life Science, licensed under [CC Attribution 4.0 International](https://creativecommons.org/licenses/by/4.0/).
Its peripheral nerves are derived from [Z-Anatomy](https://github.com/Z-Anatomy/Models-of-human-anatomy),
licensed under [CC Attribution-ShareAlike 4.0 International](https://creativecommons.org/licenses/by-sa/4.0/);
`feature/twin/src/main/assets/twin_systems.bin` is shared under the same licence.
