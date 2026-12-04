# Edalen Academy Android App

A lightweight Android wrapper (WebView) around the Edalen Academy site:

https://edalenacademy.edalenacademy.workers.dev

The website and its Supabase / Backblaze features stay hosted online, so **site updates show up in the app automatically**. Rebuild the APK only when you change the app code in this repo.

## Get the APK

1. Open the **Releases** page of this repo and download `Edalen-Academy.apk` from the **latest** release.
2. Or open **Actions**, pick the newest green run, and download the artifact at the bottom.
3. Uninstall the old app first if Android refuses to update it.

## Build

- **Debug APK**: builds automatically on every push to `main` (or run the workflow by hand).
- **Google Play AAB**: Actions > "Build Edalen Academy for Google Play (AAB)" > Run workflow. Needs the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## Project layout

```
app/src/main/java/com/edalenacademy/app/MainActivity.java   the whole app
app/src/main/AndroidManifest.xml                             permissions and screen settings
app/src/main/res/                                            icon, colours, theme
app/build.gradle                                             app settings and libraries
.github/workflows/                                           automatic builds
```

The site address is the `APP_URL` constant at the top of `MainActivity.java`.
