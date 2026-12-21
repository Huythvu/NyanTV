<div align="center">
<img src='github_assets/images/logo.png' alt='NyanTV Icon' style="border-radius: 50px; height: 150px; width: 150px;">

</div>

# NyanTV v2 for Android TV

[Download NyanTV.apk](https://github.com/Huythvu/NyanTV/releases/latest/download/NyanTV.apk) · [Version history](CHANGELOG.md)

One APK supports both 32-bit and 64-bit ARM Android TV devices.

**Updating from 2.0.0?** Install 2.1.0 or later over your existing app once. From then on, open **Settings → About → Updates** to check for a new stable release. Home checks once a day by default. You can turn off automatic checks at any time.

Select **Download update** and keep browsing. Return to Updates and choose **Install update** when ready. Android may ask you to allow installs from NyanTV. Confirm the system prompt and reopen NyanTV after installation.

- Browse Home, Search and Library with the TV remote. Resume an episode from Continue watching.
- Pair AniList and MyAnimeList from your phone. Choose the watched threshold and whether to sync both accounts in Tracking settings.
- Choose a playback server or let the player try another available server if a stream fails.

## Build and test

Follow the [Android setup guide](DEVELOPMENT.md) to build the app. For phone sign-in, see the [pairing service guide](pair-worker/README.md). Keep provider secrets on the server.

Run the Android unit tests and build a debug APK from the repository root.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

On Windows, use `gradlew.bat` in place of `./gradlew`.

> [!IMPORTANT]
> **NyanTV is a tracking tool only.** It does not host, provide, distribute, or endorse any streaming content, media, or third-party extensions.
>
> **User Responsibility:** Users are solely responsible for how they use the app and any third-party services or extensions they choose to interact with. Users must comply with all applicable laws, copyright, and intellectual property rights.
>
> **No Liability:** The developers of NyanTV disclaim all liability for misuse, legal issues, or violations arising from user actions. Legal concerns, including DMCA claims, should be directed to the respective third-party services, not NyanTV. The app is provided "as-is" without warranties.
>
> **Services:** NyanTV integrates only with the official APIs of supported services (AniList and MyAnimeList). Third-party extensions are the responsibility of their creators, not the NyanTV developers.
>
> **By using NyanTV, you agree to comply with our [Terms of Service](./TOS.md). Please review the ToS to understand our DMCA-compliant, tracking functionality and our non-involvement with any content or services beyond AniList and MyAnimeList.**

## Contributing

See the [open issues](https://github.com/Huythvu/NyanTV/issues) or open a pull request. Please leave credentials, pairing codes and private logs out of reports.

## Acknowledgments

This version builds on [NyanTV](https://github.com/NyanTV/NyanTV) and the work of its [contributors](https://github.com/NyanTV/NyanTV/graphs/contributors).

## License

[GNU Affero General Public License v3.0](LICENSE.md)
