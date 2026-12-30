# Changes on battery/low-risk-fixes

This branch is the Wear OS 3.5 port for the Galaxy Watch SM-R800, with the
fixes made after the public `main` tree at `14e59da`. It was tested on one
SM-R800. A flashable package is not attached here: Google and Samsung images
stay out of git.

Userspace changes live in the payload and helper scripts. Kernel follow-up
patches in `src/kernel/patches/` apply after `src/kernel/r800-wearos.patch`
and need a kernel rebuild before they reach a watch.

## Bluetooth

**Fixed.** On the earlier v1.0 kernel the controller stopped answering HCI
sniff-mode commands and the Bluetooth stack restarted. The helper now leaves
Exynos SICD idle off and keeps idle radios from being shut down.

**Result.** One field watch stayed crash-free with SICD off. On the watch
running this branch, `/sys/power/cpupm/sicd` reads `disabled`.

**Fixed.** The BCM43012 was held awake because `BT_WAKE` stayed high and the
vendor library had low-power mode off. The kernel now exposes
`/proc/bluetooth/sleep`, the Broadcom library can drop `BT_WAKE` after idle,
and a timer crash in that library is patched before the library is built.

**Result.** The same watch now reports Bluetooth low-power mode on
(`lpm=1`) with `BT_WAKE` low while the link is idle. Deep sleep itself is
still only partial, and it stays opt-in through `/oem/r800dev/android/SLEEP`.

## Idle drain and responsiveness

**Fixed.** User-mode boots had Android Doze turned off, and always-on display
was forced on at first boot. User mode now enables Doze. Always-on display is
left at the Wear OS default.

**Fixed.** The 768 MB watch was using phone-sized Dalvik heaps, zram
swap-in read-ahead, and only one online CPU. Heap start/max free are now
4 MB / 2 MB, zram `page-cluster` is 0, and both cores stay online.

**Result, measured on this watch:**

- Cold app launch about 1.1 s before the swap change, about 0.8 s after it.
  Refaults during a launch and scroll test fell from about 22,000 to under
  2,000.
- Tile swipes: 99th-percentile frame time about 200 ms on one core, about
  31 ms with both cores online. CPU pressure roughly halved.
- The 4 MB / 2 MB heap keeps about 26 MB less idle Dalvik heap across the
  running apps, with no measured change in frame times.

The live watch currently has `page-cluster` 0 and a minimum of 2 online CPUs.

## Sensors and bezel

**Fixed.** Factory calibration was not loaded into the sensor hub, and the
accelerometer and barometer were reported under generic names. The helper now
sends the factory calibration, and the sensors are named LSM6DSO and LPS22H.

**Fixed.** The rotating bezel did not change watch faces or tiles the way the
original watch did. Bezel turns now swipe faces and tiles, and a palm over
the glass can sleep the screen.

## Kernel follow-ups

These are in the branch. They are not active until a rebuilt kernel is
flashed. The watch checked for these notes did not yet have
`r800_swpno`, so the Wi-Fi scan fix below is the result recorded in the
patch, not a new measurement from that check.

- **Wi-Fi scheduled scan.** The BCM43012 firmware has no preferred-network
  offload, so Android retried a failed scan about every 2 seconds and the
  watch did not reconnect cleanly with the screen off. Software scan now
  runs on Android's interval. Recorded test: screen off, Wi-Fi off then on,
  reconnected in 9 seconds, with no failed scheduled-scan loop.
- **Panel brightness.** Brightness commands sent while the display link was
  down failed with `failed to write cmd(-22)`. Those writes are skipped until
  the panel resumes.
- **CPU thermal throttling.** The CPU cooling device was never registered
  because the device tree had no cooling name. The driver now defaults that
  name to `CPU`, so the CPU thermal zone can throttle.
- **Debug snapshot build.** A kernel built with debug snapshot off failed
  because `dbg_snapshot_save_context()` was missing. A stub supplies it.

## Watch face

`watchface/` adds the Pilot Blue Instrument face: 1 Hz second hand while
awake, ambient redraw once a minute, and heart-rate, steps, date, weather,
and battery badges.

## Still open

- Deep sleep only partially works. Suspend can still hang, which is why
  `SLEEP` remains opt-in.
- Always-on display and wireless debugging still cost battery even with
  these fixes.
- This branch does not include a rebuilt release image. Others need to
  rebuild the kernel, payload, and wireless-flash package from the sources.
