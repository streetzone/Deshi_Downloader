# Deshi Downloader

Android app: paste a video link, pick quality, download. yt-dlp and ffmpeg run inside the app.
Same interface as the Termux `downloader.py` web app.

Saved files go to **Downloads/DeshiDownloader**.

## Get the APK (free, from your phone)

1. Upload all these files to this repository (branch `main`).
2. Open the **Actions** tab. The **Build APK** workflow starts by itself (about 5 to 10 minutes).
3. When it turns green, open the **Releases** page of the repo and download `DeshiDownloader.apk`.
4. Install it (allow "install unknown apps" for your browser if asked).

If the build fails, open the failed run, copy the red error text and send it to Claude.

## Using it

- Open the app, tap **Paste**, choose Video (MP4) or Audio (MP3), quality, **Download**.
- From YouTube, Chrome or any app: **Share** the video, then choose **Deshi Downloader**. The link is filled in automatically.
- If a site stops working, tap **Update** at the bottom to get the newest yt-dlp.

## Notes

- Only works for public videos your own phone could open. Login-only videos need cookies (not included).
- `app/release.keystore` is a fixed signing key so new builds install over old ones.
- The yt-dlp wrapper version is set in `app/build.gradle.kts` (`ytdlVersion`).
- Download only content you have the right to save.
