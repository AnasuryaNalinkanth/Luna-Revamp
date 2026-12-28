# Luna

An open source music player for Android, rebuilt from scratch in Kotlin.

**Status:** early test build. It searches for songs, streams them in the background, keeps a queue and downloads songs for offline listening. The full design, library and song mixing come next.

## Build it

You need JDK 21 and the Android SDK.

```
./gradlew assembleDebug
```

The app is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Credits

- [InnerTubeX](https://github.com/MetrolistGroup/innertubex) finds and streams the music (GPL-3.0).
- [Media3](https://github.com/androidx/media) plays it (Apache-2.0).

## Licence

Luna is free software under the [GNU General Public License v3.0](LICENSE).

Luna is not affiliated with or endorsed by YouTube or Google. Using it may be against YouTube's Terms of Service, so use it at your own risk.
