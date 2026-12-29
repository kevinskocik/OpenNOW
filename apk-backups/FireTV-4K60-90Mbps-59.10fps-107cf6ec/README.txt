OpenNOW Fire TV 4K60 90 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
Version 2.9.0 (247). APK SHA-256 verified against installed base.apk before update.
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Source snapshot includes untracked Android files.
Hybrid90 in the comparison CSV. HEVC SDR 8-bit 4:2:0, NVST Direct, dynamic adjustment off.
181.294 seconds, 10714 of 10877 submitted frames displayed, 59.0975 FPS.
Controller mean 2.7324 ms, peak 61.109 ms. System CPU 57.79%, app 22.99%.
MMAP active throughout. Four pre-existing XRuns and zero additional XRuns. No UDP socket drops.
For a rebuild, copy libopennow_nvst.so to android/app/build/generated/nvstJniLibs/armeabi-v7a/
and run ./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug from android/.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-59.10fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
