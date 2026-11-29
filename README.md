# GlossCam — fully offline glossy selfie camera

* One centered **Start** button.
* Start → fullscreen **front camera**, no buttons, auto photo **every 10 s**.
* Skin-only smoothing + high-gloss "oiled" sheen (pure Kotlin pixel engine, no ML, no native libs).
* **Swipe up** (or double-tap) on the camera → gallery. Swipe left/right through photos. No buttons.
* One button: **DESTROY EVERYTHING**.

## Privacy
* Only permission: `CAMERA`. `INTERNET` / storage / audio / location are explicitly removed from the merged manifest.
* Photos are decoded, processed and held **in RAM only** — never written to disk, cache, MediaStore or network.
* `FLAG_SECURE` blocks screenshots, screen recording and the recents thumbnail.
* Leaving the app (`onStop`), back-press, or swiping the task away wipes everything and kills the process.

## Build
GitHub Actions builds `assembleRelease`, then `zipalign` + `apksigner` (v1+v2+v3) and publishes the signed APK
as an artifact and a release asset. No manual secrets required.
