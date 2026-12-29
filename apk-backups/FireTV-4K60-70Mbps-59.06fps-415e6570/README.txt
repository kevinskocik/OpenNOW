OpenNOW Fire TV 4K60 70 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
APK pulled from device and byte-matched to the debug build, version 2.9.0 (247).
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Android source includes untracked files.
The ARMv7 build helper runs from android/ with the NDK path and JNI output directory as arguments.
Fire TV debug build used -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices after the native build.
UHD70B in the comparison CSV is this build. HEVC SDR 8-bit 4:2:0, NVST Direct, dynamic adjustment off.
90.66 s, 5354/5428 submitted frames displayed, 59.056 displayed FPS. No UDP socket drops or audio underrun increase.
Event to NVST averaged 2.466 ms with one 144.103 ms peak. System CPU 57.19%, OpenNOW 21.18%.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-70Mbps-59.06fps.apk
Settings are separate from the APK. To restore 70 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 70 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
