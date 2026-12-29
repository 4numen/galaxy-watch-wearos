# Pilot Blue Instrument Watch Face

Standalone Wear OS watch face for the Galaxy Watch SM-R800 (Wear OS 3.5, API 30, 360×360 / 450×450 round).

The dial is a monochrome midnight-blue pilot instrument: silver batons, sword hands, a 1 Hz second hand, and icon-only badges for heart rate, steps, day/date, weather, and battery.

## Build

From this directory, with the Android SDK and JDK 17+:

```
.\gradlew.bat assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`.

## Install

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Then long-press the current watch face and choose **Pilot Blue Instrument**.

On first interactive use the face asks for body-sensor, activity-recognition, and coarse-location permission so it can read heart rate, steps, and local weather. Battery comes from `ACTION_BATTERY_CHANGED`. Temperature is shown in Celsius only. Wind speed, gusts, and bearing are refreshed at most once every 30 minutes. Tapping heart rate opens the reading screen, and tapping steps opens Fit activity stats.

## Runtime notes

- Interactive redraw: 1 Hz second-hand ticks while the face is awake
- Ambient redraw: once per minute
- Static dial art is cached in a bitmap when the surface size changes
- Always-on mode uses a black background, hides the second hand, and shifts pixels when burn-in protection is required
