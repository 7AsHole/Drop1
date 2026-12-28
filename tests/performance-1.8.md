# Drop1 1.8 performance check

Tested on a Windows laptop and one I2219 phone running Android 16, connected to the same 2.4 GHz Wi-Fi network. The phone reported a 72 Mbps link rate. USB carried the test controls and measurements. The app transferred the generated random files over Wi-Fi. Each destination matched its source by SHA-256.

## Transfer results

| Direction | Size | Phone state | Seconds | MiB/s |
| --- | ---: | --- | ---: | ---: |
| Android to Windows | 16 MiB | Display on | 16.2 | 0.99 |
| Windows to Android | 16 MiB | Drop1 open | 17.7 | 0.90 |
| Windows to Android | 32 MiB | Notification accepted, then screen off | 36.5 | 0.88 |
| Android to Windows | 16 MiB | Screen off before approval | 20.4 | 0.78 |
| Android to Windows | 8 MiB | Screen off before approval | 7.6 | 1.05 |
| Android to Windows | 6 MiB | Screen off before approval | 6.8 | 0.88 |

Upload timing uses the received file's write interval. Download timing includes the phone's acceptance action and polling to detect publication in Downloads. The screen-off download includes the time to switch off the displays. Results vary with the network.

The earlier foreground download was 256 MiB at about 0.73 MiB/s. The earlier upload took about 16 seconds for 16 MiB. These samples have different sizes and network conditions. They do not establish a repeatable speedup. For comparison, a direct Windows-to-phone socket test with 8 MiB of zeros and no storage writes reached 0.84 MiB/s with one stream and 1.00 MiB/s with four. Drop1 keeps a single stream and uses up to 256 KiB per copy buffer.

## Power and memory

- The original phone configuration delayed the incoming notification until Drop1 opened. The phone's **App info → Battery usage → Background power control → Allow background power usage** setting was enabled for Drop1 only. This may increase battery use. After that change, the phone received the offer in the background and completed the 32 MiB download while asleep. The temporary power lock was released.
- The longest observed interval with both displays off was 16.5 seconds, including the wait for approval. Windows woke its display before the transfer ended. The phone stayed asleep. The USB-connected tests do not cover prolonged Doze, system sleep, lid closure or two physical phones.
- Windows idle CPU was 2.2% before and 0–0.013% after, averaged over 12 seconds and normalized across eight logical processors. The v1.8 tray process accumulated 1.89 CPU seconds over about 140 minutes including transfers. The working set after use was about 15.8 MiB with about 2.1 MiB private.
- After a transfer and with listening enabled, Android averaged 23.5 MiB proportional set size (PSS) and 0.02% CPU in a 12-second sample. Another reading after two hours was 19.5 MiB PSS. The previous build had measured about 53 MiB PSS. Memory varies with shared pages, swapping and how recently the app was used. During the 32 MiB background download, Android averaged 19.0 MiB PSS and 1.56% CPU, Windows averaged 15.8 MiB working set and 0.01% CPU. CPU is app process time divided by total capacity across eight processors. Windows figures exclude the short-lived approval window.
- All five Rust tests passed, including live mDNS publication and resolution. Java loopback tests covered phone pairing, rejection, reconnection, folder batches and a 128 MiB Nearby stream on a 16 MiB heap. Physical Android-to-Android and Nearby radio transfers still need a second phone.
