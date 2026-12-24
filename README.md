# FrameScout

An Android camera app that helps you compose a photo before you take it. It finds a good frame through the ultra-wide lens, then guides you to it at 1× or 2×.

> **Status:** early version (0.1). It passes its automated tests, has been checked against real photos on a computer, and its guidance has been tried on one phone, a Samsung Galaxy M34.

## Using it

1. Choose **Subject** or **Landscape**.
2. In the **Wide** view, point at the scene and hold steady. The amber frame shows what the 1× photo would take in.
3. Tap **1×**, or **2×** for a closer frame inside that one.
4. Follow the hints to turn, tilt or level the phone until the frame turns green.
5. Take the photo. It is saved to `Pictures/FrameScout`.

The photo is always what you see on screen, and you can take one at any time, lined up or not. Tap **Wide** to look for a new frame.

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

It needs Android 11 or newer. It works best on phones that let apps use the ultra-wide lens; on others, the wide view is 1× and you can only go to 2×. Guidance needs a motion sensor (gyroscope), which most phones have.

Run the tests, which don't need a phone:

```bash
./gradlew testDebugUnitTest
```

## How it works

Each camera image is shrunk to a small brightness grid. The app finds the subject, the horizon and the point where lines meet, then scores many possible frames and suggests the best one. It remembers that frame as a direction in the room, using the motion sensor, so it can still point to it after the zoom changes.

| File | What it does |
|---|---|
| [`MainActivity.kt`](app/src/main/java/com/framescout/MainActivity.kt) | Camera, hints, mode switch and saving photos |
| [`Scout.kt`](app/src/main/java/com/framescout/Scout.kt) | Waits for a steady wide view, then follows the suggested frame |
| [`Aim.kt`](app/src/main/java/com/framescout/Aim.kt) | Turns a frame into a direction in the room, and back into a place on screen |
| [`Scene.kt`](app/src/main/java/com/framescout/Scene.kt) | Finds the subject, horizon and leading lines |
| [`Score.kt`](app/src/main/java/com/framescout/Score.kt) | Scoring for each mode; start here to tune the suggestions |
| [`GuideView.kt`](app/src/main/java/com/framescout/GuideView.kt) | Draws the frame, the way to it and the level line |

## Known limits

- Subjects that already fill much of the view can be cut off. Step back a little.
- The app knows where a subject is, not what it is, so a bright sign can win over a person.
- Guidance follows turning and tilting, not walking. If you move to another spot, tap **Wide** and find the frame again.
