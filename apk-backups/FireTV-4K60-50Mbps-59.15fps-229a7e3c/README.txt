OpenNOW Fire TV 4K60 at 50 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Android snapshot includes untracked source files.
3840x2160 HEVC SDR, NVST direct, 50 Mbps setting. 90.602 seconds, 59.149 displayed FPS, 37 shared slots.
5359 of 5436 submitted frames displayed. Codec 6.667 ms. Controller event to NVST 2.6435 ms average.
System CPU 62.851%, OpenNOW CPU 33.294%. No additional audio underruns.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-50Mbps-59.15fps.apk
The APK does not restore user settings. Verify the 50 Mbps setting after installation.
