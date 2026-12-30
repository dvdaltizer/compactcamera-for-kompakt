# CompactCamera for the Mudita Kompakt

A camera with video, albums, document scans and a locked album. Made for E Ink, in black and white.

Made by Slow Pixels, not by Mudita.

## Get the app

It's in InkApps, Mudita's app store on the Kompakt, and at [slowpixels.com/compactcamera](https://www.slowpixels.com/compactcamera/). It's free.

## Send your shots to Immich (optional)

CompactCamera can send each photo and video you take to your own [Immich](https://immich.app) server. It's off until you set it up, and the app goes online for nothing else.

1. In Immich, open your account settings and make an API key with only these permissions: `asset.upload`, `asset.update` and `asset.delete`.
2. In CompactCamera, open Settings › Immich and type your server's address and the key.

Shots wait for Wi-Fi unless you allow mobile data, for photos and videos separately. Photos in the Locked album go to Immich's locked folder. What you delete in Immich is deleted from the phone too, and what you move into its locked folder or out of it moves into the Locked album or out of it, the next time CompactCamera is open. The phone's copies can also be deleted some days after they're sent, if Immich still has them.

## Build it

It's written in Kotlin with Jetpack Compose. You need JDK 17 and the Android SDK. Then run:

```
./gradlew assembleRelease
```

Without a key of your own, the build is signed with Android's debug key. An app you build yourself can't install over the one from InkApps or slowpixels.com, because the keys are different.

This is the code of version 1.0.12. I work on the apps privately and share the code here, so a few comments mention notes that aren't included.

## License

My code is under the [MIT license](LICENSE), © 2026 David Altizer. Other people's work in the app keeps its own license:

- **Text and code reading** uses Google's ML Kit, which isn't open source and comes under Google's own terms.
- **Libraries and fonts** are listed in [NOTICES.txt](app/src/main/assets/licenses/NOTICES.txt).

The license covers the code. It doesn't cover the Slow Pixels name, the app's name or its icon. If you publish your own version, give it a name and icon of its own.
