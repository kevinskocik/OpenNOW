Slot90 Fire TV AFTKRT performance baseline. OpenNOW 4K Test 2.9.0 (247).
3840x2160 60 fps 90 Mbps cap, NVST HEVC 8-bit 4:2:0 SDR, direct MediaTek, MMAP.
120.973 s, 7143 displayed, 59.046 FPS. 26 shared slots, 108 gaps above 25 ms.
3.027 ms local controller average. No new underruns or missing packets.
Source includes Slot90 changes. slot.patch is the delta from Selective90.
To rebuild, extract android-source.tar.gz and copy libopennow_nvst.so into
android/app/build/generated/nvstJniLibs/armeabi-v7a/ before running from android/
./gradlew -PfireTvTest=true -x :app:buildNvst -x :app:processDebugGoogleServices :app:assembleDebug
To restore the binary preserving existing settings, run
adb -s 192.168.1.126:5555 install -r OpenNOW-Slot90.apk
Settings and sign-in are stored separately on-device. Capture analysis script references original local paths.
