# Luna

An open source music player for Android, rebuilt from scratch in Kotlin.

**Status:** beta. Download the newest version from [Releases](https://github.com/AnasuryaNalinkanth/Luna-Revamp/releases). Luna checks for updates when it opens.

## What it does

- Searches YouTube Music, streams in the background and downloads songs for offline listening
- Shows lyrics that follow the song
- Keeps likes, playlists, saved albums and a queue on the phone, with no account needed
- Copies a library from YouTube Music, if you choose to sign in
- Crossfades between songs, or lines up their beats with Auto Mix
- Gives each playlist its own transitions with Custom Mix, which has an editor with waveforms, styles, EQ and filters
- Skips broken songs, and lets you pick another version of one

## Build it

You need JDK 21 and the Android SDK.

```
./gradlew assembleDebug
```

The app is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Credits

- [InnerTubeX](https://github.com/MetrolistGroup/innertubex) finds and streams the music (GPL-3.0).
- [LRCLIB](https://lrclib.net) has lyrics that YouTube Music doesn't. It sees the title and artist of songs whose lyrics you open, and can be turned off in Settings.
- [Media3](https://github.com/androidx/media) plays it (Apache-2.0).
- [Beat This!](https://github.com/CPJKU/beat_this) finds where a bar starts ([MIT](licenses/Beat-This-MIT.txt)). Luna has its small model, with the weights in half precision.
- [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) hears singing, and [LiteRT](https://github.com/google-ai-edge/LiteRT) runs both models (Apache-2.0).
- [Concentus](https://github.com/lostromb/concentus) decodes songs to find their beats ([BSD-3-Clause](licenses/Concentus-BSD.txt)).
- [Funnel Display and Funnel Sans](https://github.com/Dicotype/Funnel) are the typefaces ([OFL-1.1](licenses/Funnel-OFL.txt)).

## Licence

Luna is free software under the [GNU General Public License v3.0](LICENSE).

Luna is not affiliated with or endorsed by YouTube or Google. Using it may be against YouTube's Terms of Service, so use it at your own risk.
