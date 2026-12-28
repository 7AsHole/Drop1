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

## Follow-up with Android's temporary Wi-Fi prompt

After approval on the unlocked phone, Android joined the Windows autonomous Wi-Fi Direct group as a Wi-Fi client. Subsequent sends reconnected automatically in these tests. The Windows direct interface used 192.168.137.1, separate from the router network on 192.168.100.x. Four random files matched by SHA-256. USB staging and hashing are excluded from the timings.

| Direction | Size | Observed timing |
| --- | ---: | --- |
| Phone to laptop, initial test | 32 MiB | 6.53 s file write interval. The transfer ended before TCP sampling started. |
| Phone to laptop | 64 MiB | 6.75 s to the approval action and 11.80 s from acceptance to publication, averaging 5.42 MiB/s after approval. All 73 established socket samples used the direct interface. |
| Laptop to phone | 64 MiB | 13.31 s from acceptance to saved, averaging 4.81 MiB/s including connection setup. The first direct socket appeared at 3.42 s, with 44 direct samples. |
| Phone to laptop, displays switched off after setup | 32 MiB | 6.98 s after acceptance, averaging 4.58 MiB/s. All 40 socket samples used Direct. Android stayed asleep during sampling. The Windows display woke after 2.57 s. |

Timings use elapsed time to detect the completed file. Polling adds some uncertainty. This verifies the Android compatibility route in both directions. The original P2P join, phone-to-phone radio path, uninterrupted dual-screen-off operation and long-term Doze behavior remain unverified.
