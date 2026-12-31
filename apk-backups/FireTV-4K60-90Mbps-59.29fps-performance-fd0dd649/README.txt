OpenNOW Fire TV performance baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
2.9.0 (247). Verified installed SHA-256. Android source from e62ea14 with tuning.patch already applied.
SmoothInput90, 3840x2160 60 fps 90 Mbps cap, HEVC 8-bit 4:2:0 SDR, NVST Direct.
120.906 seconds, 7168 displayed of 7252 submitted, 59.286 FPS, 1.158% missed.
Controller mean 3.097 ms, peak 37.49 ms. Late VSync 10.52%. Longest gap 50.03 ms.
System CPU 59.89%, app 22.96%. MMAP throughout. No new XRuns or inserted silence.
18 ms PCM discarded. Zero packet deficit or UDP socket drops.
For a rebuild, copy libopennow_nvst.so to android/app/build/generated/nvstJniLibs/armeabi-v7a/
and run ./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug from android/.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-59.29fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
