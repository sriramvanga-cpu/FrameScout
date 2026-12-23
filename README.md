# FrameScout

An Android camera app that helps you compose a photo before you take it. It looks at the scene through the ultra-wide lens, suggests a frame, and guides you until the shot is lined up.

> **Status:** early version (0.1). It passes its automated tests and has been checked against real photos on a computer, but it has not been tried on a phone yet.

## Using it

1. Choose **Subject** or **Landscape**.
2. Point at the scene and hold steady. A suggested frame appears in amber.
3. Follow the hints to turn, tilt or level the phone until the frame turns green.
4. Take the photo. The app zooms to the suggested frame and saves the picture to `Pictures/FrameScout`.

You can take a photo at any time, lined up or not.

| Mode | Best for | How it picks a frame |
|---|---|---|
| Subject | A person, a tree or an object | Finds what stands out most and places it well, with room around it |
| Landscape | Views, roads, water and buildings | Looks at the horizon, leading lines, symmetry and clean edges |

## Privacy

Scenes are analysed on the phone. The app asks only for the camera permission and has no internet access.

## Building

You need JDK 17 or newer and the Android SDK, with platform 37 and build tools 36.0.0. Open the folder in Android Studio, or run:

```bash
./gradlew assembleDebug
```

The app is written to `app/build/outputs/apk/debug/app-debug.apk`. To install it on a connected phone:

```bash
./gradlew installDebug
```

It needs Android 11 or newer. It works best on phones that let apps use the ultra-wide lens; on others, suggestions are zoomed in.

Run the tests, which don't need a phone:

```bash
./gradlew testDebugUnitTest
```

## How it works

Each camera image is shrunk to a small brightness grid. The app finds the subject, the horizon and the point where lines meet, then scores many possible frames and suggests the best one. It follows that frame as the phone moves.

| File | What it does |
|---|---|
| [`MainActivity.kt`](app/src/main/java/com/framescout/MainActivity.kt) | Camera, hints, mode switch and saving photos |
| [`Scout.kt`](app/src/main/java/com/framescout/Scout.kt) | Waits for a steady view, then follows the suggested frame |
| [`Scene.kt`](app/src/main/java/com/framescout/Scene.kt) | Finds the subject, horizon and leading lines |
| [`Score.kt`](app/src/main/java/com/framescout/Score.kt) | Frame sizes and scoring for each mode; start here to tune the suggestions |
| [`GuideView.kt`](app/src/main/java/com/framescout/GuideView.kt) | Draws the frames and the level line |

## Known limits

- Subjects that already fill much of the view can be cut off. Step back a little.
- The app knows where a subject is, not what it is, so a bright sign can win over a person.
- Suggested photos can use less than 1x zoom, where phones usually use the ultra-wide lens. Quality may be lower than a normal 1x photo.
