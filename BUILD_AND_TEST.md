# Build and test

## Requirements

- JDK 21
- Android SDK with platform 36, NDK 28.1.13356709 and CMake 3.22.1
- `local.properties` pointing at the SDK, for example `sdk.dir=/home/you/android-sdk`

Gradle (8.14.3), the Android Gradle Plugin (8.13) and Kotlin come with the wrapper.

## Build and verify

```bash
chmod +x gradlew tools/*.sh
./tools/build_and_verify.sh
```

This runs the unit tests, builds the debug APK and runs Android lint. The APK is written to
`app/build/outputs/apk/github/debug/app-github-debug.apk`.

There are two flavours of the same app:

| Flavour | Application id | For |
|---|---|---|
| `github` | `au.opendepth.app` | The APK in this repository's `download/` folder and GitHub releases |
| `play` | `com.seabathy.app` | The Google Play listing |

The same steps one at a time:

```bash
./gradlew testGithubDebugUnitTest   # unit tests
./gradlew assembleGithubDebug       # debug APK
./gradlew lintGithubDebug           # Android lint
./gradlew assembleGithubPhone       # the GitHub APK (release-fast, signed with this computer's debug key), ARM only
./gradlew assembleGithubPhone -PallAbis   # the same with the Intel libraries too, for the emulator
./gradlew bundlePlayRelease         # the Google Play bundle (.aab), signed with the upload key, see below
```

## Release builds and signing

A signed release build needs a keystore, which is never part of the repository. Create
`keystore.properties` at the repository root (it is gitignored):

```properties
storeFile=keystore/seabathy-release.jks
storePassword=...
keyAlias=seabathy
keyPassword=...
```

If you don't have a keystore yet, create one:

```bash
mkdir -p keystore
keytool -genkeypair -v -keystore keystore/seabathy-release.jks \
  -alias seabathy -keyalg RSA -keysize 2048 -validity 10000
```

`./gradlew bundlePlayRelease` then writes a signed
`app/build/outputs/bundle/playRelease/app-play-release.aab`, ready to upload to Google Play
(with Play App Signing, Google re-signs it for users; this key is your upload key). Without
`keystore.properties` the release build is unsigned and won't upload or install.

- **Back up the keystore.** Android only installs an update over an existing install when
  both are signed with the same key. A lost key means every user has to uninstall before
  installing the next release.
- **The GitHub APK has its own key too.** `assembleGithubPhone` signs with this computer's
  debug key, `~/.android/debug.keystore` (on Windows
  `C:\Users\<you>\.android\debug.keystore`). Every GitHub release so far is signed with it
  (certificate SHA-256 `9B:0E:DD:8A:AE:F5:D3:9A:C2:B4:78:73:53:47:B8:06:74:CF:72:FA:3B:0F:97:9E:4A:CD:E1:BB:AB:B0:8F:65`),
  so it is the GitHub release key: back it up like the upload key (with a copy off this
  computer), and only build GitHub releases on a computer that has it. Its password is the
  SDK's well-known default, so the file itself is the only protection: keep it private. A
  build signed with any other key cannot update the copies people already have.
- **Debug and release builds don't mix.** Debug builds are signed with the SDK's shared
  debug key, so installing a release build over one fails with
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Uninstall the debug build first.

## Device smoke test

The unit tests cover the logic that runs on the JVM (see
[DEVELOPMENT.md](DEVELOPMENT.md#tests)). Map rendering, the native GDAL path and the
screens need a device or emulator (`arm64-v8a` or `x86_64`):

1. Open the app and check the last map position and waypoints are restored.
2. Switch through the basemaps, including a custom XYZ map if one is set up.
3. Import raster and vector MBTiles. Change visibility, opacity and order.
4. Import the same file name twice and check both layers stay available.
5. Import a GeoTIFF depth survey. Check it is in the right place, then open **Colours** and
   change the palette and depth range: the layer should recolour without reimporting.
6. Import a GeoTIFF over 300 MB, or a BigTIFF, and check it draws and sharpens as you zoom
   in (the GDAL path).
7. Import an RGB GeoTIFF and check it appears as imagery, with no depth colours.
8. Add a satellite layer, lower its opacity and check the depths show through.
9. In **Settings → Online map layers**, add a few presets.
10. Delete the imported layers and check the app stays stable.
11. Create, edit, jump to and delete waypoints, including a note.
12. Enter coordinates as DD, DDM and DMS.
13. Plan a route and check distance, bearing and ETA.
14. Export GPX and open it in another app. Names containing `&`, `<` and `"` should come
    through intact.
15. Turn GPS off and on, try locate and follow, and send the app to the background and back.
16. Rotate the screen and check the layers and waypoints are restored. On a phone on its side the
    top bar becomes a rail down the left (Settings → Map display → Sideways layout: Automatic),
    MOB at its foot and the coordinates beside it; the tide chip, values box, chips, compass,
    scale bar, credit line and cards all clear it. Rail side Right mirrors it; Top bar always
    puts the bar back. On the emulator: `adb shell settings put system accelerometer_rotation 0`,
    then `adb shell settings put system user_rotation 1` (sideways) and `0` (upright); set
    `accelerometer_rotation` back to 1 after.
17. Open a depth layer in 3D and check it renders and rotates smoothly.
18. Turn the GPS on: the boat should show within a couple of seconds. With Android's
    Location switched off, the app should say so.
19. **Settings → Depths → Get seabed depths**: draw a box, move it, resize it by a corner.
20. Turn on **Sea conditions** and a layer (wind, say). The forecast should show within
    seconds, the colours should stop at the shore (sharp once zoomed in), and the dot on the
    box should be green. Play the time slider.
21. **Sea conditions → Good-weather alert**: add a place on the map, then **Check now**.
22. Turn on marine park zones (**Settings → Australia**) and tap a zone.

## Releasing

Version numbers have three parts and every release adds one to the last (1.3.2, 1.3.3 …
1.3.9, then 1.4.0, 1.4.1, 1.4.2, 1.4.3, 1.4.4, 1.4.5, 1.4.6, 1.4.7, 1.4.8, 1.4.9, 1.5.0, 1.5.1, 1.5.2, 1.5.3, 1.5.4, 1.5.5, 1.5.6, 1.5.7, 1.5.8, 1.5.9, 1.6.0, 1.6.1, 1.6.2, 1.6.3, 1.6.4, 1.6.5, 1.6.6). The GitHub and Google Play builds share the number.

1. In `app/build.gradle.kts` raise `versionCode` by one and set `versionName`.
2. In `README.md` update the version badge and the download link's file name.
3. In `CHANGELOG.md` turn `## Unreleased` into `## X.Y.Z — date`.
4. Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (under 500 characters).
5. Run the unit tests, then `./gradlew assembleGithubPhone bundlePlayRelease`.
6. Check the APK: `apksigner verify --print-certs` (the same certificate as the last
   release, or phones can't update), `aapt2 dump badging` (version, not debuggable), a
   virus scan, and the device smoke test above or a `monkey` run.
7. Replace the APK in `download/` with the new one (`SeaBathy-X.Y.Z.apk`), commit as
   `X.Y.Z`, push, and create the GitHub release `vX.Y.Z` from `main` with the APK attached
   and the changelog section as its notes.
8. Check the release's file matches the build (SHA-256), it's marked Latest, and the
   README's download link works.

The Google Play bundle (`.aab`) is never committed or attached to a GitHub release.
