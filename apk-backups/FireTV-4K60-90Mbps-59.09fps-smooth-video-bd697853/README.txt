OpenNOW Fire TV smooth-video baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
Version 2.9.0 (247). APK SHA-256 verified against installed base.apk.
Android source snapshot from pre-merge commit e62ea14 (2.9.0). The separate workspace-after-merge snapshot is for reference only and includes upstream 2.9.6 changes. Profile helper retained from the low-latency archive.
Repeat90, 3840x2160 60 fps 90 Mbps cap, HEVC 8-bit 4:2:0 SDR, NVST Direct.
120.913 s, 7145 of 7243 submitted frames displayed, 59.092 FPS. Longest gap 34.57 ms.
Controller event to NVST mean 3.184 ms, peak 61.406 ms. System CPU 58.66%, app 22.68%.
MMAP throughout, no new XRuns, silence inserts, PCM discards or UDP drops.
For a rebuild, copy libopennow_nvst.so to android/app/build/generated/nvstJniLibs/armeabi-v7a/
and run ./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug from android/.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-59.09fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
