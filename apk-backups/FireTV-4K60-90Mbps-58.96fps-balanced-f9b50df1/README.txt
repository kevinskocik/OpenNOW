OpenNOW balanced baseline for AFTKRT, com.opencloudgaming.opennow.firetvtest
2.9.0 (247). Verified against installed APK. Source includes 59.29 FPS tuning plus pcm.patch.
HybridSettled90, 3840x2160 60 fps 90 Mbps cap, HEVC SDR 8-bit 4:2:0, NVST direct, dynamic adjustment off.
120.841 s, 7125 displayed of 7244 submitted, 58.962 FPS, 5.72% late VSync, 50.07 ms longest gap.
Mean event to NVST 3.201 ms, peak 33.161 ms. System 59.58%, OpenNOW 22.13%.
MMAP throughout with zero new XRuns, discarded PCM, inserted silence or packet deficit during capture.
For a rebuild, copy libopennow_nvst.so to android/app/build/generated/nvstJniLibs/armeabi-v7a/
and run ./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug from android/.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-58.96fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
