# Dusk

A calm, read-only 4chan viewer for Android, built for reading threads and watching media.

There is no posting, no account, no ads and no tracking. It doesn't copy the site's layout either: your boards become one feed, threads read like a conversation, and pictures and videos play as a slideshow.

## Features

### Browse

- **One feed** made from all the boards you follow, with a colour for each board
- Sort by **Hot**, **New**, **Active** or **Most media**. Hot is relative to each board's own pace, so quiet boards still show up
- Switch between a list and a **picture wall**
- **Visit** any board for a quick look, without adding it to your feed
- Search across your boards, hide threads and mute words

### Read

- Replies are numbered `#1`, `#2`, `#3` instead of using nine-digit ids
- Every reply shows a snippet of the post it answers. Tap it to follow the conversation
- **Best replies** collects the posts that several people answered
- Dusk remembers where you stopped and marks what's new
- Threads you keep in the **Library** stay readable as text after they are deleted online

### Watch

- **Watch all** plays an endless slideshow that moves from thread to thread
- Pictures, GIFs, WebM and MP4, with the next few loaded ahead of time
- Each thread has its own gallery, which can show only pictures or only videos

| Gesture | Action |
|---|---|
| Swipe sideways | Previous or next |
| Swipe down | Close |
| Swipe up | Save |
| Tap | Show or hide the controls |
| Double-tap a picture, or pinch | Zoom |
| Hold a picture | Save |
| Double-tap a side of a video | Skip 5 seconds back or forward |
| Hold a video | Play at 2× speed |

### Download

- Save one file, a selection or a whole thread
- Pick any folder, with optional subfolders for each board and thread
- Keep the original file names or use the site's

### Settings

Slideshow speed, text size, gallery columns, pure black background, blurred thumbnails, and a mobile data saver that loads full-size files only on Wi-Fi or when you tap. The default colours are based on the Tomorrow Night theme.

Boards marked 18+ stay hidden until you turn them on.

## Requirements

Android 8.0 or newer. On Android 8 and 9, Dusk asks you to pick a download folder the first time you save something.

## Build

You need JDK 17 or newer, Gradle 8.14 and the Android SDK with platform 36.

1. Create `local.properties` in the project root with the path to your SDK:

   ```properties
   sdk.dir=/path/to/android-sdk
   ```

2. Build and install a debug version on a connected phone:

   ```sh
   gradle :app:installDebug
   ```

Run the tests with:

```sh
gradle :app:testDebugUnitTest
```

### Release builds

```sh
gradle :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`. It is unsigned unless these two files are in the project root:

- `dusk.jks`: a keystore containing a key with the alias `dusk`
- `keystore.properties`: one line, `password=...`, used for both the keystore and the key

Git ignores both. Back them up, because Android only installs an update signed with the same key as the installed app.

### Emulator

Don't test on an Android emulator or virtual machine. It isn't necessary and it is too slow, especially in cloud sessions, so skip it: build the APK and try it on a real phone instead. The tests above don't need an emulator, so still run them.

## How it's made

Dusk is written in Kotlin with Jetpack Compose. It uses Media3 for video, Coil and Telephoto for pictures, OkHttp for networking and WorkManager for downloads.

| File | What it does |
|---|---|
| `Api.kt` | API client, rate limits and the thread cache |
| `Comment.kt` | Turns post markup into text and links replies together |
| `Feed.kt` | Combined feed, sorting and the endless slideshow queue |
| `Downloads.kt` | Background downloads and folders |
| `Store.kt` | Settings and library storage |
| `Home.kt`, `ThreadScreen.kt`, `Viewer.kt`, `SettingsTab.kt` | The screens |

It uses the official [read-only API](https://github.com/4chan/4chan-API) and follows its rules: at most one API request per second, no thread refresh within 10 seconds, and `If-Modified-Since` on repeat requests.

## Disclaimer

Dusk is an unofficial app and is not affiliated with 4chan. Everything it shows is posted by the site's users and belongs to its respective owners.

## License

Dusk is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License, version 3, as published by the Free Software Foundation. It comes with no warranty. See [LICENSE](LICENSE) for the full text.
