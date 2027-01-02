# Drop1

[![Download for Windows (.exe)](https://img.shields.io/badge/Windows-Download%20EXE-343434?style=for-the-badge&labelColor=171717)](https://github.com/7AsHole/Drop1/releases/latest/download/Drop1-Windows.exe)
[![Download for Android (.apk)](https://img.shields.io/badge/Android-Download%20APK-343434?style=for-the-badge&labelColor=171717&logo=android&logoColor=white)](https://github.com/7AsHole/Drop1/releases/latest/download/Drop1-Android.apk)

<!-- Include Drop1-Windows.exe and Drop1-Android.apk in each release so these buttons keep working. -->

Send files and folders between Windows and Android or between two Android phones. Pair once, then send from File Explorer or the Android share menu.

[Latest release and checksums](https://github.com/7AsHole/Drop1/releases/latest) · [1.9 hardware check](tests/performance-1.9.md) · [1.8 performance results](tests/performance-1.8.md)

## Quick start

1. **Windows** — Save the EXE in a permanent folder and run it. Open Drop1 from the system tray.
2. **Android 10 or later** — Install the APK and allow notifications. Enable **Listen in background** to receive files while using other apps.
3. **Pair** — Connect both devices to the same trusted Wi-Fi network. On Android, tap **Scan QR** and scan the code on the Windows dashboard or the other phone.

Use a trusted network. File contents are not end-to-end encrypted.

## Receive a file in v1.10

The Windows popup and Android receive sheet offer four actions. On Android, tap the notification to open the sheet, or use **Save**, **Copy** or **Cancel** directly from the notification.

- **Save** writes to the default destination.
- **Save as…** lets you name a single file or choose a folder for a batch.
- **Copy** approves the transfer and places the received files on the clipboard. The prompt stays open. Paste into File Explorer on Windows or an Android app that accepts file URIs. Android copies individual files from folders. Use Save to keep the folder structure.
- **Cancel** rejects an offer before transfer. After Copy, it closes the prompt without saving another copy. It does not retract the transfer or clear the clipboard.

Copy needs temporary disk space. Drop1 can clean up cached files more than a day old on a later transfer. Android can clear cached files or the clipboard earlier. Save anything you want to keep.

## Hybrid Wi-Fi Direct

Update both ends. Keep background listening enabled and grant Nearby Wi-Fi permission on Android. On older Android versions, allow location access for peer discovery. The existing trusted-network and normal approval requirements still apply.

- Selections below 10 MiB stay on shared Wi-Fi when available. Larger selections try a temporary direct group. The sender negotiates before offering a file to a phone peer or laptop. When Windows sends, the receiving phone tries the upgrade after acceptance.
- The app checks the new route against the saved pairing before sending. It uses the existing network if setup fails and that network remains available. Once the transfer starts, interrupted copies require a new send. Wi-Fi Direct support, driver behavior and screen-off network access depend on the devices.
- If Android sees the laptop group but automatic joining fails, tap the laptop in Drop1 and choose **Connect to laptop Direct group** while unlocked. On shared Wi-Fi this also asks Windows to start the group. Confirm the Android connection prompt for the Drop1 network. After the laptop authenticates, Drop1 remembers this connection method for future transfers. Android can require confirmation again. Failed automatic laptop joins pause upgrades for ten minutes to avoid slowing successive transfers.
- Windows Firewall must allow the running Drop1 executable to receive TCP 8787 from the local subnet. For mDNS discovery, allow UDP 5353 on the local subnet. Only transfer on trusted networks.
- Without a router, select **Direct** beside the paired phone on the Windows dashboard, then tap the laptop on Android and choose **Connect to laptop Direct group**. Start the transfer within 45 seconds. For two paired phones, tap the sender on the receiving phone and select **Host Wi-Fi Direct for 45 seconds**, then send from the other phone. Keep Wi-Fi on. The original pairing must already exist. Drop1 Nearby remains available for one-time phone transfers.
- Windows uses an autonomous Wi-Fi Direct group with legacy client support. Android uses the native P2P manager. Only one temporary group can be active per device. A separate Android peer listener binds to the group address on TCP 8799. No continuous peer scan is needed.

## Background transfer behavior

- After approval, you can turn off the displays. Android requests a temporary CPU wake lock and a Wi-Fi performance lock during copying. Android also requests a bounded CPU wake lock while waiting for a paired device to respond. Windows prevents automatic idle sleep during the copy. Closing the laptop lid, explicitly sleeping the computer or forcing the app to stop can still interrupt a transfer.
- A 256 KiB transfer buffer batches small reads and writes. The app streams files from storage. The Windows mDNS service checks interfaces once a minute and Drop1 still checks the primary address every six seconds.
- Keep both devices on the same trusted network for paired transfers. If a phone suspends network access during deep sleep, check its battery restrictions for Drop1. A Wi-Fi performance request can be ignored with the screen off. Drop1 does not change system power settings.

## Screen-off receiving

On the tested I2219 phone, open **Drop1 system settings → Battery usage → Background power control** and choose **Allow background power usage** if the system freezes the listener. This can increase idle battery use.

Enable **Listen in background**, allow notifications, and allow incoming notifications on your lock screen. Enable **Receive nearby** for one-time transfers. You can leave the app after setup. When private notifications are hidden, the generic lock-screen alert leaves out names, filenames and verification digits. Unlock and use the notification actions to respond.

| Request on Android | Time to accept |
| --- | --- |
| Drop1 Nearby, including NFC | 60 seconds |
| Paired Android sender | 5 minutes |
| Windows sender | 10 minutes from sending |

Update both phones for the full five-minute wait. The Android sender keeps the connection open for an extra 30 seconds to allow for delivery of the decision. Leave the sender running and keep the local connection available. If the connection is lost or Android stops the app, send again.

The app allows NFC while locked and requests screen-off operation, subject to device support and Android security settings. Deep sleep can delay network delivery. Drop1 checks again when the screen wakes and uses no continuous wake lock. If alerts are late, use **Drop1 system settings** to check notification and background battery permissions.

## Drop1 Nearby · Android only

Install the latest APK over Drop1 on both phones. Existing pairings stay separate. Nearby needs Google Play services, Bluetooth and the requested permissions. Leave Wi-Fi enabled for faster connections. There is no laptop or shared router requirement for Nearby.

1. On the receiving phone, choose a name, tap **Receive nearby** once and allow notifications and nearby device access. Older Android versions may ask for location. Your chosen name is visible to other Nearby senders while receiving is enabled. You can leave Drop1 and use another app.
2. On the sending phone, select files in Gallery or Files and tap **Share → Drop1 Nearby**. For folders, use **Add files** and **Add folder** in Drop1, then **Send to… → Drop1 Nearby**. Discovery lasts 30 seconds.
3. With NFC enabled, hold the backs of the phones together while the sender sheet is visible. The receiver needs NFC card emulation. If a locked phone does not respond to NFC, unlock and tap again or choose the phone over Bluetooth. A tap selects the phone and supplies a one-use secret. Bluetooth is still required. Alternatively, choose a name in the sender sheet and compare the four digits with the receiving notification before confirming. Decline mismatches.
4. On the receiving phone, expand the notification and tap **Save**, **Copy** or **Cancel** within 60 seconds. File content is sent only after approval. Look in Download/Drop1. A failed transfer may leave previously completed files.
5. The connection ends after one selection. Declining, cancelling, losing the connection or timing out also ends the session. Drop1 never creates a paired device or shortcut for Nearby. To stop advertising, choose **Turn off Nearby**. **Stop listening** also disables Nearby.

The receiver uses low-power advertising in the existing foreground listener. Android may prevent background service startup after reboot or a force stop. Reopen Drop1 if the listening notification disappears. Check Bluetooth, notification settings and Play services if no phone appears.

Nearby uses [Google Nearby Connections](https://developers.google.com/nearby/connections/overview) for encrypted offline connections. Google documents SDK usage analytics separately. Paired LAN and browser transfers remain unencrypted. Use a trusted private Wi-Fi network for those modes.

### Nearby verification

Run from the project root with a JDK installed.

```powershell
javac -encoding UTF-8 -d target/near-test android/src/main/java/local/dropone/PeerWire.java android/src/main/java/local/dropone/NearWire.java android/src/main/java/local/dropone/BatchReader.java tests/NearbyTest.java tests/PeerTest.java tests/ApprovalTest.java
java -Xmx16m -cp target/near-test local.dropone.NearbyTest
java -cp target/near-test local.dropone.PeerTest
java -cp target/near-test local.dropone.ApprovalTest
```

For hardware verification, keep the receiver on its home screen. Test an NFC tap, a Bluetooth decline, a Bluetooth acceptance, and a cancelled send. Check both device lists after each transfer. Verify that cancelling or declining creates no files and that a second transfer requires fresh approval. Verify advertising stops when disabled.

## Update and reconnect

Drop1 checks GitHub Releases every six hours on both Windows and Android and shows a notification when a newer version is available. On Windows, choose **Update to v…** from the tray menu or **Update & restart** on the dashboard to verify the download (HTTPS, GitHub hosts, size and SHA-256 digest when provided), replace the running EXE in place and restart. On Android, tap the update notification or **Check for updates** in the app to download, verify the APK and launch the system installer without clearing pairings. You can also exit older Windows tray instances, start the latest EXE and install the APK over the existing app manually. Update both ends before sending batches. Allow private network access for the new Windows executable. Leave listening and notifications enabled on phones that receive files.

After switching Wi-Fi, keep both devices on the same trusted network. The Android app checks the saved address first, then looks for _drop1._tcp services using short mDNS scans when needed. Candidate addresses must pass verification using the saved pairing. A different device taking an old IP does not replace the pairing. Allow time for Wi-Fi and discovery to settle before retrying. The laptop checks its primary private IPv4 address every six seconds. Android backs off for 20 seconds after an unsuccessful background laptop search.

For browser use, open the .local address displayed on the dashboard and pair there once. Bookmark that exact address. An old numeric IP bookmark cannot transfer its browser storage to a new hostname. Use the Android app if the browser does not support .local.

## Pair two Android phones

1. Install the same APK on each phone. Open Drop1, enter a recognizable name and choose Continue.
2. On one phone choose **Show my QR**. On the other choose **Scan QR** in Drop1. Allow notifications on both phones and the camera on the scanner. Keep the code private. It expires in five minutes or after one successful pairing.
3. Leave listening enabled on the receiving phone. Both devices remember each other. Listening resumes after a restart when Android permits it.
4. In Gallery or Files, select files and tap Share. Choose a named Drop1 shortcut if Android shows one, or choose Drop1 for the compact picker. A single destination or an explicitly preferred one skips the picker. Use Add files and Send to… inside Drop1 to override a preference.
5. Expand the incoming notification if necessary. Tap Save, Copy or Cancel. Save sends files to Download/Drop1. The laptop can stay off throughout.

Tap a device name to rename its local entry, set or clear the default, or remove it. Phone removal is local. Remove the entry on both phones to clear both lists. Each connection is independent. Pair every pair of devices you want to use.

Check that both phones are on the same private Wi-Fi and that the router permits direct device connections. Phones listen on TCP 8788 and Windows uses TCP 8787. Discovery requires multicast DNS on UDP 5353. Guest isolation, some VPNs and multicast filtering may block discovery. Android may limit notifications, background execution and Direct Share suggestions. Phone pairing requires the native app.

## Pair with Windows

Quit older Drop1 tray instances before starting the Windows build. Keep the executable in a stable location. The dashboard opens in your default browser. Rename the laptop before pairing. Scan its QR in Drop1 or enter its IP and code. The standard camera opens the browser client instead. Pairing codes are single use. Generate a new one for each device.

The Android app stores one laptop and multiple phones. Disconnect pauses the laptop connection. Reconnect uses its saved pairing. Forget laptop removes the pairing from both sides while connected. Rename existing Windows entries on the dashboard.

Enable the Explorer menu in Settings. Select files and folders together, right-click the selection and choose **Send with Drop1**. With multiple devices, select the named recipient from the submenu. On Windows 11 the command may be under Show more options. Existing Drop1 Explorer and startup entries are updated when you launch a new Windows build manually.

## Send a folder or mixed selection

- In Explorer, Ctrl-click files and folders and choose **Send with Drop1**. The Windows dashboard also combines **Add files** and **Add folders** until you send or clear the selection.
- On Android, use **Add files** and **Add folder** as many times as needed, then **Send to…**. Confirm access in Android’s folder picker for each folder. Files shared from Gallery still use the compact share flow.
- The receiver approves the whole selection once. Windows and Android stream file contents directly in small buffers. Folder paths and empty directory entries are included. Android saves to Download/Drop1 and Windows uses the selected destination. If interrupted, completed files and folders may remain. Retry the selection after checking available space.
- Update both endpoints before sending. Native transfers use 64-bit sizes with no 100 MiB per-file or 3 GiB batch cap. Select up to 256 top-level items and 8,192 entries including descendants, up to 64 levels deep. Keep relative paths under 2,048 UTF-8 bytes and Android-to-Windows manifests within 4 MiB. The destination filesystem may impose lower limits. Windows refuses links and junctions. Android requires a provider that reports file sizes.

On iPhone, open the dashboard's phone link in Safari on the same trusted Wi-Fi. Choose Share → Add to Home Screen, open Drop1 from its icon and pair with a fresh code. Keep the page open to receive. Browser clients receive a batch as one ZIP file. Tap it in Files to extract the contents.

## Limits and verification

- Browser uploads support up to 32 files and 16 KiB of HTTP headers. Large browser downloads may be limited by browser memory. Use the native app on Android for folders.
- Paired phones have five minutes to accept an incoming batch. Windows offers to phones expire after ten minutes. Android-to-Android transfers go directly between phones. Mixed selections need one approval.
- Windows stores settings, pairing data and the last 50 events under AppData/Local/Drop1. Only the tray process remains after closing the dashboard.
- Build Windows with Rust stable, MSVC and the Windows SDK. Run `cargo test`, `cargo build --release` and `python tests/smoke.py`. Run `cargo test -- --include-ignored` to also exercise mDNS publication and resolution on a live private network. Set DROP_LARGE=1 to include the 500 MiB upload test. The tests use loopback, temporary profiles, a temporary registry test key and native test windows.
- Build Android with SDK 36, Gradle 9.3.1 and JDK 17 or newer. Run `gradle -p android assembleRelease`. This optimized local APK uses the existing debug key to update previous sideloads. Use a separate private signing configuration before public distribution.
- Run the standalone networking test with `javac -d target/peer-test android/src/main/java/local/dropone/PeerWire.java tests/PeerTest.java` followed by `java -cp target/peer-test local.dropone.PeerTest`. This uses three loopback endpoints without a Windows receiver.
