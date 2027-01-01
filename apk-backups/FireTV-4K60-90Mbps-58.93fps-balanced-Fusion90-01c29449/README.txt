Fusion90 | Balanced Fire TV baseline | 4K60 HEVC 90 Mbps
AFTKRT | com.opencloudgaming.opennow.firetvtest | 2.9.0 (247)

The archived APK matched the installed base.apk by SHA-256 over ADB.
The device was left unchanged. The stream profile was 3840x2160, 60 fps,
90 Mbps cap, HEVC 8-bit 4:2:0 SDR, NVST direct hardware decode and MMAP.
Fusion90 uses the exact 59.29 FPS scheduler and Trim90 controller priority.

Five-minute capture (301.985 s)
58.927 displayed FPS, 59.963 decoded FPS, 2.698 ms local event-to-NVST
latency, 19.457 ms mean scheduling lead, 315 confirmed presentation losses.
60.88% system CPU, 22.03% app CPU. MMAP stayed active with zero new XRuns,
6 ms inserted silence and no discarded PCM. The run did not sustain 59.2 FPS.
The benchmark folder includes the trace, CSVs and timing analysis utilities.

Verify from this directory
shasum -a 256 -c SHA256SUMS

Restore the exact APK if needed
adb connect 192.168.1.126:5555
adb -s 192.168.1.126:5555 install -r -t OpenNOW-Fusion90.apk

Preferences and credentials live separately on the device. An in-place
update interrupts playback. Verify the profile above after restoring.

Rebuild from this directory with the Android SDK and JDK configured
mkdir -p rebuild
tar -xzf android-source.tar.gz -C rebuild
mkdir -p rebuild/android/app/build/generated/nvstJniLibs/armeabi-v7a
cp libopennow_nvst.so rebuild/android/app/build/generated/nvstJniLibs/armeabi-v7a/
cd rebuild/android
./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug

The source snapshot already includes the changes. The patch is for comparison
with Trim90. The library beside this file is the pre-strip Gradle input.
Use the archived APK for exact binary and signature restoration.
