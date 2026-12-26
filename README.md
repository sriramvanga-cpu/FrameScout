# FrameScout

An Android camera app that helps you compose a photo before you take it. It finds up to three good frames through the ultra-wide lens, then guides you to the one you choose, at the zoom that fits it.

> **Status:** early version (0.1). It has been tried briefly on one phone, a Samsung Galaxy M34, at one indoor scene. It passes its automated tests, and the way it chooses frames was checked on 157 test pictures on a computer. See [Known limits](#known-limits).

## Using it

1. Choose **Subject** or **Landscape**.
2. In the **Wide** view, point at the scene and hold steady. Each coloured frame shows what the photo would take in, and is as large as its subject needs. Often there is only one. They are numbered from the left, not ranked.
3. Tap the frame you like. The nearest zoom button changes to the exact zoom for it, so **1×** may become **1.3×** or **0.7×**. Tap that button. The other one goes to a closer or wider frame of the same subject. If you don't choose, you are guided to the one nearest the middle.
4. Follow the hints to turn, tilt or level the phone until the frame turns green.
5. Take the photo. It is saved to `Pictures/FrameScout`.

The photo is always what you see on screen, and you can take one at any time, lined up or not. Tap **Wide** to look for a new frame.

| Mode | Best for | Frames |
|---|---|---|
| Subject | A person, a tree or an object | The smallest that holds the subject whole |
| Landscape | Views, roads, water and buildings | The same, and a low sun is kept whole |

## Privacy

Scenes are analysed on the phone. The app asks only for the camera permission and has no internet access.

## Building

You need JDK 17 or newer and the Android SDK, with platform 37 and build tools 36.0.0. Open the folder in Android Studio, or run:

```bash
./gradlew assembleDebug
```

It is built for phone processors only (`arm64-v8a` and `armeabi-v7a`), so it does not run on an x86 emulator.

The app is written to `app/build/outputs/apk/debug/app-debug.apk`. To install it on a connected phone:

```bash
./gradlew installRelease
```

Use this one to try the app or time it. A debug build finds frames more slowly. For now it is signed with your debug key, so replace that before sharing the app.

It needs Android 11 or newer. It works best on phones that let apps use the ultra-wide lens; on others, the wide view is 1× and every frame is closer than that. Guidance needs a motion sensor (gyroscope), which most phones have.

Run the tests, which don't need a phone:

```bash
./gradlew testDebugUnitTest
```

## How it works

Once the wide view is steady, three small models look at it: one finds what draws the eye, one finds things such as people, animals and cars, and one finds faces. Each thing, each row of like things and each other spot that draws the eye is an idea for a photo. The app gives each idea a frame that holds it, avoids cutting other things, and leans towards the rule of thirds. The best frame comes first, and up to two more join it if they score well and clearly differ. It uses the smallest frame that holds the subject whole, from 45% to 85% of the wide view. A small person or animal can also get a 2× frame.
Landscape works the same way, but also looks for a low sun and keeps it whole.

Frames wider than 1× are taken by zooming the ultra-wide camera, closer ones by the main camera. The app follows the frames with a small brightness grid of each camera image, so the models only run again when the scene changes. It remembers them as directions in the room, using the motion sensor, so it can still point to them after the zoom changes.

If the models fail, the app says so and finds one frame from the brightness grid alone. It tries the models once more for the next scene, then stays with the simple way until it is reopened.

| File | What it does |
|---|---|
| [`MainActivity.kt`](app/src/main/java/com/framescout/MainActivity.kt) | Camera, hints, mode switch and saving photos |
| [`Scout.kt`](app/src/main/java/com/framescout/Scout.kt) | Waits for a steady wide view, then follows the suggested frames |
| [`Aim.kt`](app/src/main/java/com/framescout/Aim.kt) | Turns a frame into a direction in the room, and back into a place on screen |
| [`Eyes.kt`](app/src/main/java/com/framescout/Eyes.kt) | Runs the models |
| [`Seen.kt`](app/src/main/java/com/framescout/Seen.kt) | Prepares the picture for the models and reads their answers |
| [`Suggest.kt`](app/src/main/java/com/framescout/Suggest.kt) | Chooses the frames; start here to tune the suggestions |
| [`Scene.kt`](app/src/main/java/com/framescout/Scene.kt) | Without the models: finds the subject, horizon and leading lines |
| [`Score.kt`](app/src/main/java/com/framescout/Score.kt) | Without the models: scoring for each mode |
| [`GuideView.kt`](app/src/main/java/com/framescout/GuideView.kt) | Draws the frames, the way to the chosen one and the level line |

## Known limits

Not yet tried on a phone:

- Taking a photo, and following the guide until the frame turns green.
- People, outdoor views and holding the phone sideways.
- How good photos from the zoomed ultra-wide camera look. In the test pictures, seven in ten first frames were wider than 1× and would use it.

Known from the test pictures, which were judged by AI and not by people:

- The app recognises 80 kinds of things. Others, such as trees, statues, signs and waterfalls, can be cut. This was the most common fault.
- A frame can hold the subject but miss what gives it meaning, such as a cook without the pan.
- In Landscape, frames can be loose, aim too low and show too much ground. It has not been shown that they beat a slightly tighter copy of the whole view.
- Most scenes get one frame, not several.
- It nearly always suggests something, even when nothing in view is worth a photo.
- A frame takes in at most 85% of the view. Subjects larger than that are cut off. Step back a little.

In use:

- On the Galaxy M34, the first frame appears about 2 seconds after opening the app. Finding frames in a new scene takes about 0.4 seconds once the view is steady.
- Suggestions can keep changing while the phone is hand-held, and two frames can overlap a lot.
- The zoom buttons can partly cover the number of a frame that sits low.
- When a scene is lost and found again, the suggestions can change.
- Guidance follows turning and tilting, not walking. If you move to another spot, tap **Wide** and find the frame again.

## Models and licences

The models and their licences are in [`LICENCES.txt`](app/src/main/assets/LICENCES.txt), and the parts of LiteRT, which runs them, in [`LITERT_NOTICES.txt`](app/src/main/assets/LITERT_NOTICES.txt). Both are also inside the app.
