This is a Kotlin Multiplatform project targeting Desktop (JVM). The desktop UI talks to a C++ receiver through JNI.

The native receiver supports a Nooelec NESDR SMArt v5 through the standard RTL-SDR `librtlsdr` API. It captures IQ samples at 2.4 MS/s and plays 48 kHz mono audio through the Windows default audio output. The receiver supports wide FM for the `Music radio etc.` 80–108 MHz area, AM for 108–117.975 MHz VOR/ILS beacon audio and 118–137 MHz civil airband voice, and narrow FM for 137–138 MHz weather-satellite downlinks, 138–144 MHz unclassified/variable services, 144–146 MHz amateur 2 m, 146–156 MHz land-mobile/rail services, and 156–174 MHz marine/ship radio. Selecting a frequency chooses the expected analogue mode automatically; the mode buttons allow an explicit override.

## DAB+

`174–240 MHz` is available for DAB+. DAB+ is not analogue audio: choose an exact Band III channel centre (for example `220.352 MHz`, channel `11C`), then select `Discover DAB+ Services`. The application builds and runs the vendored [welle.io](https://www.welle.io/) OFDM/FIC/MSC and DAB+ AAC decoder directly inside `radio_native`; no `welle-cli.exe`, browser, or separate decoder installation is used. It displays the decoded ensemble name and DAB+ audio-service names, plays the selected service through Windows audio, and refreshes the station's Dynamic Label Segment as the `Now playing` rolling text. Legacy MPEG Layer-II DAB audio is not enabled in this Windows build.

The embedded decoder and the analogue receiver share the RTL-SDR dongle exclusively: the app stops analogue capture before DAB discovery and stops DAB capture when tuning back to analogue reception. DAB discovery requires the local x64 RTL-SDR library and a receivable ensemble; the UI reports an empty result or native device/decoder error rather than synthesizing services. The `udev` permissions warning is Linux-specific and is not a Windows setup step. If `usb_open error -3` appears on Windows, close any application using the dongle and use Zadig to bind the RTL2832U `Bulk-In, Interface 0` device to `WinUSB`; do not install `rtl-sdr.rules`.

The decoder source is vendored under `native/third_party/welle.io`. Its root `COPYING` covers welle.io's GPL-2.0-or-later code; the DABlin-derived DAB+ decoder sources carry GPL-3.0-or-later notices. The integrated application therefore needs to be distributed under GPL-3.0-or-later compatibility when the embedded decoder is included; the official license text is at <https://www.gnu.org/licenses/gpl-3.0.html>. Preserve upstream source notices and the licenses shipped under `native/third_party/welle.io/src/libs` (including FAAD2, KISS FFT, and FEC); the vendored source and this CMake integration are part of the corresponding source.

`Scan Analogue VHF Band` sweeps the full 80–240 MHz span and displays averaged RF power, including measured RF activity in the 174–240 MHz DAB+ allocation. This is a raw power sweep, not DAB+ decoding; use DAB service discovery for ensemble and station data. The coloured intervals and legend describe the expected service and listening mode, while the cyan line is the actual measured power; they do not indicate that a signal is present. Scanning briefly pauses audio and restores the selected frequency afterwards. `Fine Tune to Peak` uses the live local spectrum to search within ±150 kHz and excludes tuner-centre DC. The 146–174 MHz land-mobile and marine/ship-radio ranges default to a 2.5 kHz post-demodulation audio low-pass filter; tuning elsewhere restores the 15 kHz default. `Auto Audio Bandwidth` estimates occupied width and can select an 8, 10, 12, or 15 kHz filter. These are audio filters, not RTL-SDR hardware IF bandwidth control.

The analogue receiver decodes FM RDS Programme Service names and RadioText when a station broadcasts them; RadioText may include artist/title information but is not guaranteed. It does not decode VOR/ILS navigation data, weather images/telemetry, SSB, CW, APRS, DMR, encrypted traffic, DAB slideshow images, or non-DAB digital services. Observe local laws and operational restrictions when receiving airband, military, or other radio services. The visualisation is a short-window RF power view, not a time-history waterfall.

`Enable 156.8 MHz Emergency Watch` checks marine Channel 16 during analogue or DAB+ playback. When the channel is outside the current RTL-SDR capture window, the app performs a brief check about every 30 seconds, interrupting audio (and restarting DAB synchronization if needed); a sustained detected signal takes priority on 156.800 MHz until the signal is quiet, then the prior station or DAB service is restored. Short calls may be missed during the check interval, reception is never simultaneous on one dongle, and this energy detector is not a guaranteed maritime distress alert system.

On Windows, put the x64 RTL-SDR library at `desktopApp/src/main/resources/native/librtlsdr.dll`. If your download is named `rtlsdr.dll`, rename it to `librtlsdr.dll` at this location. Keep any companion DLLs required by that build (for example, its matching `libusb` DLL) in the same `native` resource directory so they are packaged with the app. At runtime, the app extracts the bundled DLLs to one temporary directory and loads the companion libraries and RTL-SDR library before the JNI bridge; no system `PATH` change is needed. Bind the dongle's RTL2832U USB interface to the WinUSB driver using Zadig; its Device Manager port/hub location is physical-location information only and is not used by the app. If the library, driver, or device is unavailable or already in use, the UI shows the reason instead of crashing.

The repository does not include the proprietary/vendor-supplied DLL. Add your trusted x64 build locally at the path above; make sure its companion DLLs come from the same distribution and match its architecture.

* [/shared](./shared/src) is for code that will be shared across your Compose Multiplatform applications.
  It contains several subfolders:
    - [commonMain](./shared/src/commonMain/kotlin) is for code that’s common for all targets.
    - Other folders are for Kotlin code that will be compiled for only the platform indicated in the folder name.
      For example, if you want to use Apple’s CoreCrypto for the iOS part of your Kotlin app,
      the [iosMain](./shared/src/iosMain/kotlin) folder would be the right place for such calls.
      Similarly, if you want to edit the Desktop (JVM) specific part, the [jvmMain](./shared/src/jvmMain/kotlin)
      folder is the appropriate location.

### Running the apps

Use the run configurations provided by the run widget in your IDE's toolbar. You can also use these commands and
options:

- Desktop app on Windows (requires CMake and a JDK):
    - Standard run: `./gradlew.bat :desktopApp:run`
    - The run task builds the C++ DLL with CMake and packages it as a runtime resource.

### Running tests

Use the run button in your IDE's editor gutter, or run tests using Gradle tasks:

- Desktop tests: `./gradlew.bat :desktopApp:test :shared:jvmTest`

The C++ receiver state uses an observer interface; the JNI bridge registers a snapshot observer and exposes receiver commands and snapshots to Kotlin. This keeps the boundary small while separating receiver state from device control.

---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html)…
