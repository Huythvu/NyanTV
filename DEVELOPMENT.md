# Development Setup Guide

Looking to contribute? Great! Here's everything you need to get started with NyanTV development.

## Tech Stack

NyanTV is built with modern Android development tools:
- **Language:** Kotlin
- **UI Framework:** Jetpack Compose for Android TV
- **Architecture:** MVVM with Clean Architecture
- **Build System:** Gradle with Kotlin DSL
- **Minimum SDK:** Android 8.0 (API 26)
- **Target SDK:** Android 15 (API 35)

## Prerequisites

### Android Studio
Download and install the latest stable version of [Android Studio](https://developer.android.com/studio). We recommend using at least **Android Studio Hedgehog (2023.1.1)** or newer.

During installation, ensure these components are selected:
- Android SDK
- Android SDK Platform
- Android TV System Image (for emulator testing)

### JDK 17
NyanTV uses Java 17. Android Studio bundles a compatible JDK, but if you need to manage multiple versions:
- **Windows/Linux:** [SDKMAN!](https://sdkman.io/)
- **macOS:** [jEnv](https://github.com/jenv/jenv) or `brew install openjdk@17`

### Android TV Emulator (Optional)
For testing on a virtual device:
1. Open Android Studio
2. Go to **Device Manager** → **Create Device**
3. Select **TV** category (e.g., "Android TV 1080p")
4. Choose a system image (API 30+ recommended)
5. Finish the setup

> [!TIP]
> If you have a physical Android TV device, you can connect it via ADB over network for testing.

## Project Setup

### 1. Clone the Repository
```bash
git clone https://github.com/Huythvu/NyanTV.git
cd NyanTV
```

### 2. Open in Android Studio
- Select **File → Open**
- Navigate to the cloned repository folder
- Wait for Gradle sync to complete

### 3. Configure the Android build

For phone sign-in, follow the [V2 Worker guide](pair-worker/README.md). Google Secret Manager holds the AniList client secret for Cloud Run. Cloudflare holds the signing key and MyAnimeList credentials. The Android app uses the following settings in an untracked `local.properties` at the repository root.

```properties
PAIR_BASE_URL=https://YOUR-HOST
MAL_CLIENT_ID=your_public_mal_client_id
```

Omit `PAIR_BASE_URL` for a local build without new sign-ins. Existing authenticated sessions can still call the tracker APIs while their access tokens remain valid. The old Vercel endpoint and developer token helper are incompatible with V2.


### 4. Build and run

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
./gradlew :app:installDebug
```

Use `gradlew.bat` on Windows. The build looks in `local.properties` first and then Gradle project properties. In GitHub Actions set the repository variable `PAIR_BASE_URL` and configure the public MAL client ID through the existing `MAL_CLIENT_ID` setting.

## Publishing a release

Update the app version, increment the Android version code and add the matching entry to the in-app changelog. After merging, push a tag matching the version name, such as `v2.0.0`, on the tested main commit. The release workflow verifies the signature, version and native playback libraries for both `armeabi-v7a` and `arm64-v8a` before publishing a single `NyanTV.apk`. Debug builds retain emulator support. To retry a failed build, rerun the workflow on that tag.

Signing uses the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` and `KEY_ALIAS`. Keep a separate recoverable backup of the original keystore and its password outside the repository. Changing the signing key prevents in-place updates. Only run the signing workflow on trusted release tags.

## Project Structure

```
app/
├── src/
│   ├── main/
│   │   ├── java/com/nyantv/
│   │   │   ├── data/           # Data layer (repositories, APIs)
│   │   │   ├── extensions/     # Aniyomi extension support
│   │   │   ├── player/         # Video player
│   │   │   ├── ui/             # Compose UI components
│   │   │   │   ├── anime/      # Anime detail screen
│   │   │   │   ├── home/       # Home screen
│   │   │   │   ├── library/    # Library screen
│   │   │   │   ├── player/     # Player screen
│   │   │   │   ├── screens/    # Detail, Search, PlayerTab
│   │   │   │   ├── settings/   # Settings screens
│   │   │   │   ├── theme/      # App theming
│   │   │   │   ├── utils/      # Helper functions
│   │   │   │   └── widgets/    # Reusable components
│   │   │   └── viewmodel/      # AppViewModel
│   │   └── res/                # Resources (drawables, fonts)
└── build.gradle.kts            # App-level build config
```

## Development Workflow

### Code Style
- We follow [Kotlin Coding Conventions](https://kotlinlang.org/docs/coding-conventions.html)
- D-pad friendly navigation patterns for TV
- Compose components should follow [TV Compose Guidelines](https://developer.android.com/develop/ui/compose/tv)

### Testing
```bash
# Run unit tests
./gradlew test

# Run instrumented tests (requires device/emulator)
./gradlew connectedAndroidTest
```

## Troubleshooting

### Gradle Sync Issues
- **File → Invalidate Caches and Restart** in Android Studio
- Delete `.gradle/` folder and sync again
- Check that you're using JDK 17 in **File → Project Structure → SDK Location**

### Build Errors
```bash
# Clean build cache
./gradlew clean

# Refresh dependencies
./gradlew build --refresh-dependencies
```

### API Keys Not Found
- Verify your `local.properties` exists in the project root
- Check that property names match exactly (case-sensitive): `ANILIST_CLIENT_ID`, not `anilist_client_id`
- For CI builds, check that `-P` flags are correctly passed

### Emulator Not Showing in TV Mode
- Ensure you selected a **TV** device profile, not a phone/tablet
- The emulator should show a TV interface with D-pad navigation
- Enable **Host GPU** in emulator settings for better performance

### API Connection Issues
- Verify your API keys in `local.properties`
- Check network permissions in `AndroidManifest.xml`
- Ensure the redirect URL matches exactly: `nyantv://callback`

## Community

Feel free to reach out for help or discussion:
- [Telegram](https://t.me/NyanSupport)
- [Discord](https://discord.gg/y2vaFPXs4F)
- [Stoat](https://stoat.chat/invite/fKzse8yy)

We're always happy to assist contributors! 🎉
