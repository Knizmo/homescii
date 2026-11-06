<p align="center">
  <img src="docs/banner.svg" alt="homescii, in block letters beside a turning ascii earth" width="640">
</p>

<p align="center">
  Animated ascii art widgets for your Android home screen.<br>
  240 pieces from <a href="https://ascii.rest">ascii.rest</a>, or your own GIFs turned into coloured dots.
</p>

<p align="center">
  <img src="docs/home-screen.gif" alt="A home screen with four animated ascii widgets: earthrise over the moon, a spinning donut, a gauge and an erupting volcano" width="320">
  <br>
  <sub>Widgets drawn by the app's own renderer, shown on a mock home screen.</sub>
</p>

---

## What it does

- **Browse every ascii.rest piece.** Scenes, data meters, creatures, 3D shapes, physics, logos and more, all playing live in an ascii.rest-style gallery. New pieces show up as they're published, and a built-in copy works offline.
- **Put any of them on your home screen.** There's one widget, and you can resize it to any size. The art scales to fit.
- **Tune each widget.** Choose a card background or none, opacity, rounded or square corners, and speed. You can also edit text and labels, such as the gauge's label, banner text or the typewriter's phrases.
- **Playlists.** Give a widget several pieces and it switches between them every 5 minutes up to every 24 hours.
- **Your own GIFs.** Pick any GIF or picture on your phone and it becomes dots in colour, like the ascii.rest scenes. It's converted on the phone; nothing is uploaded.
- **Tap a widget to edit it.**

## Screens

<p align="center">
  <img src="docs/screens.png" alt="Four app screens: the gallery, a piece with its options, a widget's settings, and GIF import" width="100%">
</p>
<p align="center"><sub>gallery · a piece and its options · a widget's settings · GIF to ascii</sub></p>

## Install

1. Download `homescii-1.0.0.apk` from [Releases](../../releases) on your phone.
2. Open it. Android will ask you to allow installs from your browser or files app. Allow it, then install.
3. Either open a piece and tap **[add to home screen]**, or long-press your home screen → widgets → **homescii**.

You need Android 8.0 or newer.

## How the widgets move

An Android widget can't run code or animate by itself the way a web page can. homescii hands the home screen a short loop of pictures inside a `ViewFlipper`, and the home screen flips through them on its own:

```text
 ascii.rest piece         engine.js                 the phone                     the home screen
┌──────────────────┐    ┌───────────────────┐    ┌──────────────────────────┐    ┌──────────────────┐
│ frame(t) → text  │──▶ │ up to 6 s of      │──▶ │ CellRenderer draws each  │──▶ │ ViewFlipper      │
│ + colour / cell  │    │ frames, ≤ 15 fps  │    │ frame at the widget's    │    │ flips the frames │
└──────────────────┘    └───────────────────┘    │ size; Planner picks how  │    │ by itself, and   │
                                                 │ many and where to cut    │    │ stops when it's  │
                                                 └──────────────────────────┘    │ not showing      │
                                                                                 └──────────────────┘
```

- **Almost no battery.** Nothing of the app runs while a widget animates.
- **The loop cut.** Most pieces don't repeat exactly, so the planner looks for the frame that best matches the first one and loops there. Pieces and GIFs that do repeat exactly are kept whole, so their loop restarts without a visible jump.
- **Sharp vs long.** Android limits a widget update to about 6 bytes of bitmap per screen pixel. The **loop** setting decides how to spend that:

  | loop | picture | length |
  | --- | --- | --- |
  | sharp | full resolution | ~1.5 s |
  | balanced | slightly scaled | ~3 s |
  | long | softer | ~5.5 s |

  Text-only pieces are stored as alpha masks and coloured by the home screen, so they fit 4× more frames.

## Build

You need JDK 17 or newer and the Android SDK (platform 35).

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew testDebugUnitTest   # GIF decoder, GIF → dots, loop planner
./gradlew assembleDebug       # or assembleRelease with a keystore.properties (see app/build.gradle.kts)
```

Or open the folder in Android Studio.

<details>
<summary>Project layout</summary>

```text
app/src/main/
├── assets/
│   ├── web/            the app's screens (gallery, piece, widget editor, GIF import), ascii.rest style
│   ├── lib/            built-in copy of the ascii.rest pieces + mount.js (MIT, © bas3line)
│   └── fonts/          JetBrains Mono, subset (OFL)
└── java/app/homescii/
    ├── MainActivity.kt     WebView host; ConfigureActivity for newly placed widgets
    ├── LocalClient.kt      serves the screens at https://homescii.local/
    ├── Bridge.kt           window.HS: what the screens can ask of the phone
    ├── Library.kt          pieces: kept → cached → built in → live from ascii.rest
    ├── FrameData.kt        a clip: cells + palette indices, frame by frame
    ├── Planner.kt          frame count vs sharpness, and where to cut the loop
    ├── CellRenderer.kt     draws cells like ascii.rest's canvas; block glyphs as exact rectangles
    ├── WidgetUpdater.kt    builds the ViewFlipper loop and sends it
    ├── Scheduler.kt        playlist timer, pin callback, boot
    ├── GifDecoder.kt       small complete GIF decoder (LZW, interlace, disposal)
    └── ImageToCells.kt     pictures → " ·•●" dots with a median-cut palette
```

</details>

## On Oppo / ColorOS (and other strict battery savers)

If a playlist stops switching, go to **Settings → Apps → homescii** and:

- allow **auto launch**;
- allow **background activity**;
- set battery use to **unrestricted**.

The app's **[widgets]** screen has a button that opens this page.

## Credits

- **The art:** every piece is from **[ascii.rest](https://ascii.rest)** by **[bas3line](https://github.com/bas3line)** ([source](https://github.com/bas3line/ascii)), MIT licence. homescii bundles a copy of the pieces and the `mount.js` player, with their licence in [`app/src/main/assets/lib/LICENSE-ascii.rest.txt`](app/src/main/assets/lib/LICENSE-ascii.rest.txt). The banner at the top was made with ascii.rest's own `bannerSvg`. Go star the original.
- **The font:** [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), SIL Open Font Licence 1.1 ([`OFL-JetBrainsMono.txt`](app/src/main/assets/fonts/OFL-JetBrainsMono.txt)).

## License

[MIT](LICENSE) © 2026 Knizmo. The bundled ascii.rest pieces keep their own MIT licence, © bas3line.
