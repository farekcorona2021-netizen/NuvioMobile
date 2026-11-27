# CleanSkip

CleanSkip skips categories of objectionable content during streaming playback by downloading
[VideoSkip](https://videoskip.herokuapp.com/) `.skp` files and seeking past matching scenes.

## How it works

1. The player resolves an IMDb id for the current movie or series.
2. `SkipEngine` searches VideoSkip by title, verifies the IMDb id on the video page, and for
   series also verifies the exact season/episode before downloading a skip file.
3. The `.skp` file is parsed into timestamped scenes and cached in memory and on disk.
4. `SkipController` watches playback position and seeks to the end of an enabled scene.
5. Manual seeks into a scene suppress that scene; rewinding before it makes it eligible again.
6. Scene ends are clamped to the media duration, and scenes starting past the duration are
   ignored.

## Categories

- Sex & Nudity
- Violence & Gore
- Profanity
- Drugs
- Frightening & Intense Scenes

Each category can be toggled independently in **Settings → Playback → Skip segments**.
CleanSkip has its own persisted settings and sync payload entries; it does not share state with
the Intro/Outro skip feature.

## Safety behaviour

- Only `http://` and `https://` sources are queried.
- A skip file is only accepted when its page matches the expected IMDb id; series also require the
  exact season and episode.
- Playback is paused, loading, ended, scrubbing, before the initial seek, during party control, or
  during an Intro/Outro auto-skip: CleanSkip does not seek.
- Each scene is skipped at most once per playback session. Negative lookups are cached briefly to
  avoid hammering VideoSkip.
- Network failures are non-fatal and never block playback.

## Build and verification

`.github/workflows/cleanskip-debug-build.yml` runs the CleanSkip Android host tests and builds a
full debug APK on a GitHub-hosted runner. The APK is uploaded as the
`nuvio-cleanskip-full-debug` artifact.

## Known limitations

- **Android only.** The iOS bridge is intentionally a no-op; the settings row is currently shared
  with iOS and should be hidden or implemented there later.
- **IMDb is required.** If the active metadata has no IMDb id and TMDB conversion fails, CleanSkip
  does not run. This is deliberate: title-only matching could apply timestamps from the wrong title.
- **VideoSkip availability.** Lookups depend on `videoskip.herokuapp.com`. If the service is down or
  changes its HTML, CleanSkip silently does nothing.
- **Multiple releases/cuts.** VideoSkip can host several skip files for the same title. The current
  implementation uses the first parseable file that matches the title/IMDb id (and S/E for series).
  Timestamps can still differ between releases or cuts of the same episode.
- **No severity threshold.** Enabling a category skips every scene in that category regardless of
  the reported severity.
- **No manual offset or in-player skip button.** Automatic skipping only; users can seek manually.
- **No downloaded/local file support.** Local `file://` and `content://` playback is not queried.
