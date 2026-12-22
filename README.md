# Mindy Buds

**[Download Android 0.2.22 APK](https://github.com/COREkunas/Mindy-Buds-Public/releases/download/v0.2.22/MindyBuds-0.2.22.apk)** · [Setup and user guide](ANDROID.md) · [Release notes and SHA-256](https://github.com/COREkunas/Mindy-Buds-Public/releases/tag/v0.2.22)

Android 12 or later. The APK includes experimental R018 and Samsung AZD2 firmware. Installing the app does not flash your earbuds. **Flashing or restoring can permanently damage your Buds.** Read the guide and check compatibility before proceeding.

Android 0.2.22, the Windows companion and experimental firmware research for Galaxy Buds4 Pro (SM-R640, R640XXU0AZD2).

The Android app captures both sides of a phone call with compatible R018 firmware. It offers manual Record and Stop controls, optional one-call arming, balanced playback, local recording management and transfer to Forge. English is the default. Lithuanian is available in Settings.

**Record only with agreement from all participants.** Keep recordings and device logs private. The source tree contains source code and development notes. It excludes recorded calls, signing keys, hardware captures, installers and firmware images.

## Project map

| Path | Contents |
| --- | --- |
| apps/android | Android services, UI and resources |
| apps/shared | Java protocol, audio, transfer code and tests |
| apps/desktop | Windows app, local storage and smoke test |
| research/call-audio | Embedded audio source |
| research/firmware-tools | Python build, simulation and analysis tools |
| research/cli | Windows Bluetooth and diagnostics tools |
| R016.md through R022.md | Historical test notes and update procedures |

## Windows development

Use Python 3 and JDK 17. Set BUDS_JDK or JAVA_HOME to the JDK directory. Place the Maven Central JARs below at the paths in apps/libs/provenance.json and verify their SHA-256 hashes there.

- org.jetbrains.kotlin:kotlin-stdlib:1.9.23
- com.squareup.okhttp3:okhttp:4.12.0
- com.squareup.okio:okio-jvm:3.6.0
- org.json:json:20240303

From the repository root, run `python apps/build.py --desktop` to package the Windows app. Use `--desktop-test` for the Windows smoke test or `--test` for shared tests. Some integration tests depend on private transfer captures or local firmware files and cannot run from a clean checkout.

For Android, set ANDROID_SDK_ROOT to a directory containing android-36/android.jar and android-37.0/ with the Android build tools. Set BUDS_SIGNING_KEY to an existing development keystore with alias mindybuds-development and supply BUDS_SIGNING_PASSWORD through the local environment. The command `python apps/build.py --android` also requires both local images checked by apps/build.py.

- research/FOTA_R640XXU0AZD2.bin
- research/call-audio/r018/R640XXU0AZD2-call-audio-R018.EXPERIMENTAL.bin

## Hardware limits

The source uses example addresses 02:00:00:00:00:01 and 02:00:00:00:00:02, a demo name, a placeholder phone serial and a blank Windows endpoint ID. Review hardware bindings locally before device testing. Preserve model, version, pairing and battery checks.

**Flashing or restoring firmware can permanently disable one or both earbuds.** Recovery is unverified. Stock restore requires responsive compatible hardware. Historical scripts can modify devices and should be reviewed before use.
