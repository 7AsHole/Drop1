# Drop1 1.9 hardware check

One I2219 running Android 16 and one Windows laptop were available. The phone was connected by USB for control and observations. Test payloads went through Drop1 over Wi-Fi.

| Test | Result |
| --- | --- |
| Windows autonomous group | Started, advertised the expected SSID on 2442 MHz and stopped. An early crash on driver unload was fixed by retaining the WinRT apartment. One rapid restart returned unavailable. Subsequent starts worked. |
| Android P2P join to Windows | Two development builds attempted the join with the phone asleep. Both timed out, including the channel-specific attempt. |
| Large batch fallback | 16 MiB and 12 MiB generated files both matched by SHA-256 over shared Wi-Fi after failed joins. The Windows display woke after about 11 seconds during the 16 MiB test. |
| Small file on the final build | 3 MiB transferred phone to laptop on the LAN, verified by SHA-256. Windows reported the display off before acceptance through completion and the phone reported asleep. File write interval was 3.33 seconds. |
| Idle after using Direct | Windows working set 23.5 MiB, private 2.4 MiB, 0.0% CPU sampled for 12 seconds. Android listener PSS 7.9 MiB just after startup and 15.4 MiB after the small file. |
| Automated checks | Five Rust tests, live mDNS, Clippy and Java protocol tests passed. Loopback checks include authenticated direct preparation and rejection of unpaired callers. |

The final APK adds a ten-minute laptop retry cooldown and a separate Android connection prompt. Verification requires an unlocked phone to approve that network. Two physical phones are required for a radio test of the Android peer path. These results establish no direct-link throughput or deep sleep guarantee.
