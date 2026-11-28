# NOVA Player — Android Mobile + Android TV

A native Android player for playlists and streams that the user is authorized to access.

## Included features
- Phone/tablet and Android TV launcher entry point
- Load an M3U playlist from an HTTP(S) URL or import a local M3U file
- Channel list, text search, category (`group-title`) filter, country (`tvg-country`) filter
- Favorites saved locally
- Media3/ExoPlayer playback with HLS support and player controls
- Open a local video file
- GitHub Actions CI builds Debug and unsigned Release APKs
- Version tags (`v*`) publish both APKs to GitHub Releases

## Limitations
- Xtream login and Stalker/MAC portal integration are not included.
- Country filter only works when playlist entries provide `tvg-country` metadata.
- No EPG, VOD catalog, subtitles/audio track selector, catch-up, DRM, or cloud sync.
- APKs are not signed for production distribution. A private signing setup is needed for Play Store/production use.
- Android SDK build has not been run in this environment; GitHub Actions is configured to perform the first remote build validation.

## Build with GitHub Actions
1. Create a GitHub repository.
2. Upload the contents of this project folder to the repository root (not the outer folder).
3. Push to `main` or `master`, or open a pull request.
4. In the repository's **Actions** tab, open **Nova Player Android CI**. Successful runs contain `NovaPlayer-APKs` artifacts with Debug and unsigned Release APKs.
5. To publish APKs as a GitHub Release, push a version tag, for example `v1.0.0`. The workflow attaches APKs to that tag's Release.

## Build locally
Open this folder in Android Studio, let Gradle sync, then run the `app` configuration on a phone or Android TV device/emulator.

## Privacy
Playlist URLs may contain private credentials/tokens. This app stores the last entered playlist URL locally to reload it; do not share logs or screenshots that expose private URLs. Use only playlists and streams you are authorized to access.
