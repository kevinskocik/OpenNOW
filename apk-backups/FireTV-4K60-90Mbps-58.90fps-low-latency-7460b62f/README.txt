OpenNOW Fire TV low-latency 4K60 90 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
Version 2.9.0 (247). APK SHA-256 verified against installed base.apk before reboot.
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Source snapshot includes untracked Android files.
Startup90 in the comparison CSV. HEVC SDR 8-bit 4:2:0, NVST Direct, dynamic adjustment off.
181.318 seconds, 10680 of 10844 submitted frames displayed, 58.902 FPS. Two 50 ms gaps. Late VSync 5.82%.
Controller event to NVST mean 2.4884 ms, peak 41.536 ms. System CPU 58.90%, app 22.49%.
MMAP active throughout. Zero new underruns, no retries, 816 frames (17 ms) of silence inserted. No UDP socket drops. Cold boot MMAP verification pending at archive time.
For a rebuild, copy libopennow_nvst.so to android/app/build/generated/nvstJniLibs/armeabi-v7a/
and run ./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug from android/.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-58.90fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
