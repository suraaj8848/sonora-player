# Build Sonora

All three versions are built on Linux. No Windows is needed.

## Tools
| For | Needed |
|---|---|
| All | JDK 21 in `~/Android/jdk-21`, Gradle 9.9.4 in `~/Android/gradle-9.9.4`, Android SDK in `~/Android/Sdk`, Rust, about 6 GB of free memory |
| Android | NDK 30.0.16248370, `cargo-ndk`, Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` |
| Linux | `dpkg-dev`, `fakeroot`, `binutils`, `ffmpeg`, `python3` |
| Windows | `gcc-mingw-w64-x86-64-win32` with binutils 2.47 or newer (or `KALI=1`, which takes them from a container), `nsis`, Rust target `x86_64-pc-windows-gnu` |

## Build
```
./build.sh             # the version named in the Gradle files
./build.sh 0.8.0 13    # a new version; the second number must go up every time
```
The files are then in `out/`. The PC packages contain the phone app, so the phone can update from the PC.

## Signing the phone app
Android accepts an update only if it has the same signature as the installed app. Make your own key once and keep it safe:
```
keytool -genkeypair -keystore android/sonora.jks -alias sonora -keyalg RSA -keysize 4096 -validity 10000
```
Then write `android/keystore.properties`:
```
storeFile=sonora.jks
password=<your password>
```
Git ignores both files. Never publish them. Without them the phone app is built unsigned, and Android does not install it.

## Signing the list of files
The app installs an update from GitHub only if `SHA256SUMS.txt` in the release is signed with the same key, and names the file:
```
./sums.sh 0.8.0 out android/sonora.jks android/keystore.properties
```
Put `SHA256SUMS.txt` and `SHA256SUMS.sig` into the release together with the other files. With a key of your own, also replace its public half, `desktop/res/sonora.pub`:
```
keytool -exportcert -rfc -keystore android/sonora.jks -alias sonora | openssl x509 -pubkey -noout > desktop/res/sonora.pub
```

## Where things are
| Folder | What |
|---|---|
| `shared/` | Screens, library, sync: used by all versions |
| `android/` | Phone app, and the bridge to the Rust engine |
| `desktop/` | PC app |
| `windows/` | Starter and setup for Windows |
| `core/` | Rust: sound engine, links, reading of pages |
| `tests/` | Tests with the real apps, on a hidden screen or a test phone |

`tests/pc.sh` runs the PC tests. The tests in `tests/` expect Linux, and those for the phone an Android emulator.

`cloud/` and `Cloud.kt` are an older way to sync through a server. It is switched off.
