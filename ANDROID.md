# Mindy Buds for Android

[Download Mindy Buds 0.2.22 for Android](https://github.com/COREkunas/Mindy-Buds-Public/releases/download/v0.2.22/MindyBuds-0.2.22.apk) · [Release notes and checksum](https://github.com/COREkunas/Mindy-Buds-Public/releases/tag/v0.2.22)

**Experimental software for Galaxy Buds4 Pro (SM-R640) and Android 12 or later.** Recording both sides of a call requires R018 on the earbuds. Installing the APK alone does not change the earbuds. This project is independent of Samsung.

## Install on your phone

1. Download **MindyBuds-0.2.22.apk** from the release. GitHub’s source archives contain code and cannot be installed on a phone.
2. Open the APK from Downloads. If Android asks, allow your browser or file manager to install apps from this source, then tap **Install**. Turn that permission off again afterward. If Android blocks the app as unsafe, stop.
3. Open **Mindy Buds**. Allow **Nearby devices** and **Notifications** when prompted. English is the default. To switch, open **Settings → App language → Lietuvių**.

**Already using a development build?** This public build uses a different signing key with the same app ID. Android cannot install it over the development build. Keep your existing installation if you need its data. Before uninstalling, use **Export original** for each recording you need and verify that the copies play outside the app. Uninstalling removes app data.

## Connect and check your Buds

1. Pair both earbuds in your phone’s Bluetooth settings. Enable calls for the paired device. Confirm both earbuds are connected and working.
2. End calls, pause media and turn off **Floating call button**. Charge each earbud to at least 50% and the phone to at least 30%. Keep both earbuds awake, close to the phone and connected.
3. In **Settings → Firmware update**, select the correct paired Buds and tap **Check earbuds**. If Android asks for permission, grant it and tap again. Checking does not flash firmware.
4. If you see **R018 is already running. No update needed.**, skip installation. Go to **Home → Choose earbuds** and select that same pair. If a check fails or the model or version is unclear, stop.

## First-time R018 installation

**Flashing or restoring can permanently disable either or both earbuds. Recovery is unverified.** Only proceed on Galaxy Buds4 Pro **SM-R640** with **R640XXU0AZD2 on both earbuds**. The Android installer and restore process have been tested offline. Neither a first-time Android flash nor an Android stock restore has been verified on physical earbuds. Do not rely on restore as a rescue method.

1. Complete the checks above. If R018 is already running, do not flash again. If the check explicitly confirms eligibility, review the target within two minutes using **Review and install R018**.
2. Confirm you own the selected pair and understand the risk of permanent damage. Only if you accept it, tick the warning, type **R018** and tap **Install R018**.
3. Keep the phone nearby with Bluetooth on. Do not start calls, play music, close the app or interrupt the transfer. Wait for both earbuds to restart and reconnect.
4. Tap **Check earbuds** again. Package acceptance alone does not verify installation. If the result is unconfirmed, stop and do not retry. After R018 is confirmed, test both earbuds, call audio, music, controls, ANC, ambient mode, reconnecting and charging.

### Return to Samsung AZD2

This removes Buds call capture and leaves saved recordings on the phone. It only works with responsive, compatible earbuds running R018 and cannot repair unresponsive hardware. The same charge, connection and permanent damage warnings apply.

Open **Settings → Restore Samsung firmware → Check earbuds**. After a successful check, select **Review restore** within two minutes. Verify the pair and target. If you accept the risk, tick the acknowledgment, type **STOCK** and tap **Restore**. Do not interrupt the transfer. After both earbuds reconnect, tap **Check earbuds** on the restore page. If the result is unconfirmed, do not repeat the transfer.

## Record a call

Get everyone’s agreement before recording. Use a short test call first. Have both people speak at the beginning and end, then listen back before relying on longer recordings.

- **Whole call** — On **Home**, tap **Record a call** before dialing. Wait for **Earbuds ready**, then dial within five minutes and keep audio routed through your Buds. Unconfirmed audio buffered in memory is discarded. Recording stops when call audio disconnects or four hours after preparation.
- **Part of a call** — Enable **Floating call button**. Allow **Appear on top** for Mindy Buds, return to the app and tap the setting again. During a Buds call, green means ready. Tap **Record**, then **Stop**. Wait for saving to finish before starting another segment. Hiding the button does not stop recording. Earlier words are not saved.
- **Check the result** — Open **Recordings**, select the new entry and tap **Play**. Check both voices, the first and last words, and any **Audio gaps** warning. Bluetooth interruptions or switching audio routes can shorten a recording.

## Manage and send recordings

Select an entry in **Recordings** to play, rename, favorite or **Export original**. **Delete all** includes favorites and filtered-out items. Deletion also removes associated local transcripts. Exported files and Forge copies remain separate.

**Forge is optional.** Choose **Send to Forge** on a recording. Sign in with your MindyLink server address, email and password. Approve the phone in Forge on first use. Select an online computer, choose the recording type and tap **Send / resume in Forge**. Confirm and keep the app open. Forge receives a 16 kHz mono copy. The original stays on your phone.

## Troubleshooting

- **No paired devices** — Check Bluetooth and Nearby devices permission, then choose **Settings → Refresh device list**.
- **No floating button** — Check **Appear on top**, enable the button again and confirm that the active call uses the selected Buds.
- **Missing words** — Use pre-arming before dialing, keep the phone near the Buds and avoid switching routes. Full coverage is not guaranteed.
- **Reporting a problem** — Share only the app version, phone model, Android version, Buds firmware version and redacted error message. Keep recordings, addresses, serial numbers, credentials and raw diagnostic captures private.

