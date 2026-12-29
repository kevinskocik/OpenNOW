OpenNOW Fire TV 4K60 90 Mbps baseline, AFTKRT, com.opencloudgaming.opennow.firetvtest
APK pulled from device and byte-matched to the debug build, version 2.9.0 (247).
Base commit fe27de3ddf45dbffb9489e8dd80df2e0d359026b plus local changes. Android source includes untracked files.
The ARMv7 build helper runs from android/ with the NDK path and JNI output directory as arguments.
Fire TV debug build used -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices after the native build.
UHD90B in the comparison CSV is this build. HEVC SDR 8-bit 4:2:0, NVST Direct, dynamic adjustment off.
90.668 s, 5347/5434 submitted frames displayed, 58.973 displayed FPS. No UDP socket drops or audio underrun increase.
Event to NVST averaged 2.437 ms with a 35.129 ms peak. System CPU 59.81%, OpenNOW 22.69%.
Verify from this directory with shasum -a 256 -c SHA256SUMS
Restore the APK with adb -s 192.168.1.126:5555 install -r -t OpenNOW-FireTV-90Mbps-58.97fps.apk
Settings are separate from the APK. To restore 90 Mbps on the same custom 4K60 profile with OpenNOW idle, run
adb -s 192.168.1.126:5555 install -r -t profile-helper.apk
adb -s 192.168.1.126:5555 shell am instrument -w -e uhdLatencyMbps 90 -e class com.opencloudgaming.opennow.FireTvProfileInstrumentedTest#prepareUhdLatencyTest com.opencloudgaming.opennow.firetvtest.test/androidx.test.runner.AndroidJUnitRunner
adb -s 192.168.1.126:5555 uninstall com.opencloudgaming.opennow.firetvtest.test
