OpenNOW Fire TV 1440p60 50 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Android snapshot includes untracked sources.
2560x1440 HEVC SDR, active profile 8-bit 4:2:0, NVST direct, 50 Mbps cap. HDMI 4K59.94.
90.54 seconds, 59.62 displayed FPS. Displayed 5398 of 5434. Codec 6.157 ms. Local input 2.4345 ms.
Verify with shasum -a 256 -c SHA256SUMS
Restore with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-1440p-59.62fps.apk
Settings are separate. Choose 8-bit 4:2:0 with HDR off to reproduce this run.
