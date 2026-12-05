# Ondelune

*music by moonlight* — a bit-perfect, vinyl-turntable music player for Android 14 and later, designed for the Galaxy Z Fold 7.

## Version 0.2

### The deck
- **Unfolded:** a photo-real room drawn from the active skin. The record turns in perspective on the platter, with its album art in the label, a fixed sheen that shifts as you tilt the phone, and a lamp-coloured glint. The tonearm is drawn in code: it lifts and drops on a cue lever, travels with the music and returns to rest at the end.
- **Cover screen ("Moonrise"):** a huge record rises from the top edge, a gold arm rests on it and a thin arc on its rim marks progress. Title, artist, three line-art controls and a hairline volume with a crescent-moon thumb sit below. A small readout such as `24/96` opens the Output panel.
- **Tabletop:** half-fold the phone and the deck glides into the top half, with the controls and sleeves below. Changing posture never stops the record.
- **Gestures:** drag the record to scrub, flick it left or right for the next or previous song, pull down for search, swipe up for the crate, hold the record for the queue, swipe in from the right edge for lyrics.
- **The lamp:** tap for *Lights down*, double-tap to change its warmth (amber, candle, moonlight), hold it for the sleep timer (15, 30, 45, 60 minutes or the end of the album). While the timer runs the lamp dims; at the end the music fades (Enhanced mode), the arm returns and the lamp clicks off. Skins without a lamp offer the same through a small glow dot.
- **Record swap:** on a new song the arm lifts and returns, the record slides back into its sleeve and the next one slides out.

### Your library
- MediaStore scan with folders, genres, years, track numbers, dates added and (where Android provides them) sample rate and bit depth. Folder art (`cover.jpg`, `folder.jpg`, `front.jpg`) is used when a file has no embedded art.
- **Whole phone** or **Chosen folders**, with an exclude list and a **Sync** button that asks Android's media scanner to index new files.
- **The crate:** Albums, Artists, Genres, Folders (a folder tree), Songs (A–Z with a letter rail), Recent, Playlists and Smart lists. It fades away by itself after a few idle seconds.
- **Search:** diacritic-insensitive and forgiving (initials such as `cdl` find *Clair de Lune*), with format filters (FLAC, Hi-Res, 24-bit, 96 kHz+, DSD, Lossy), a small tag that says why each result matched, recent searches and search inside saved lyrics.
- **Long-press menu:** play next, add to queue, add to playlist, favourite, go to album, artist or folder, track info.
- **Queue:** a stack of records seen edge-on; hold to reorder, swipe to remove, tap to jump.

### Playlists, smart lists and moods
- **Mixtape builder:** a cassette drawn in code, the name hand-written on its label, reels that turn as you add songs, a collage or photo cover. M3U and M3U8 import and export.
- **Smart lists:** rules on format, bit depth, sample rate, play and skip counts, last played, favourites, artist, album, genre, year or decade, composer, folder, date added, duration and mood, with ALL/ANY, a limit, an order and a live count. Ready-made: Hi-Res Only, Forgotten Gems, Never Played, Most Loved, Fresh Arrivals, Late Night.
- **Mood engine:** while the phone charges, Ondelune listens to about 40 seconds of each song and measures loudness, dynamics, brightness, tempo and pulse. Moods (Midnight Calm, Golden Hour, Rainy Window, Late Night, Spark, Deep Focus) combine these with your tags, the hour and your habits. Songs not yet analysed use their tags.
- **Statistics:** a play counts after half the song or four minutes; a skip counts when the song changes within 30 seconds.

### Sound
- **Bit-perfect** (16-bit, unchanged from 0.1) and **Enhanced** output, with an Output panel that explains what reaches the DAC and why.
- **Enhanced only:** a 10-band graphic EQ, a parametric EQ with up to ten bands and a pre-amp, AutoEQ `ParametricEQ.txt` import, soft-clip protection and a gentle fade between songs. In bit-perfect mode every tool is bypassed and the samples pass through untouched.
- **Hi-res float path (experimental, off by default):** see the limits below.

### Lyrics
Sidecar `.lrc` or `.txt` files first, then [LRCLIB](https://lrclib.net) on Wi-Fi (can be turned off). Synced lines glow one by one on the back of the dust cover; tap a line to jump there.

### The rear panel
Long-press the wordmark (unfolded), long-press the format readout (cover) or use the crate's *Rear panel* tile. The deck turns around to show its back: Library, Audio, Look, Lyrics & art and Backup. Backup exports everything (playlists, smart lists, statistics, favourites, moods, EQ and settings) to one `.ondelune.json` file and restores it.

## Skins

Midnight is built in. Four more are downloaded on demand from this repository:

| id | name |
|---|---|
| `modern` | Modern Audiophile |
| `walnut` | 70s Walnut |
| `dj` | DJ Direct-Drive |
| `gramophone` | Vintage Gramophone |

The app fetches them from `https://raw.githubusercontent.com/jangrahimanshu417-ctrl/Ondelune/main/skins/`, so **the repository must stay public and the branch must be `main`**. The constant is `SkinStore.BASE_URL`.

Each pack is a folder with `skin.json`, `plate_unfolded.webp` (square room with an empty platter and only the arm's pivot tower), `plate_cover.webp` (2:3 portrait background) and `preview.webp` (600×600). `skins/index.json` lists the packs and their files.

Art locations:
- `app/src/main/assets/skins/midnight/` — Midnight's `plate_unfolded.webp`, `plate_cover.webp`, `preview.webp` and `skin.json`
- `app/src/main/assets/common/vinyl_topdown.png` — the shared top-down record (1024 px, transparent outside the disc and in a label hole of 0.33 × the radius)
- `app/src/main/assets/skins_preview/<id>.webp` — bundled previews of the four downloadable skins, shown before they are downloaded
- `skins/<id>/` — the downloadable packs

Missing art is never fatal: the app draws a gradient room, plinth, platter and record from the skin's coordinates.

## Fonts

Fonts are not stored in the repository. The CI workflow downloads them from the `google/fonts` repository (SIL Open Font License) into `app/src/main/assets/fonts/` before the build: Cormorant Garamond, Jost, Playfair Display, Oswald, IM Fell English and Caveat. If a download fails, the build still succeeds and the app falls back to the system serif and sans-serif.

## Sounds

The mechanical sounds and the music box are generated by `tools/gen_sounds.py` (Python and NumPy) as small 16-bit mono WAV files in `app/src/main/res/raw/`. Mechanical sounds never play while bit-perfect output is active.

## Known limits

- **Fade, not crossfade.** Songs fade out and the next fades in; they never overlap.
- **The hi-res float path is experimental.** It only becomes bit-perfect when your DAC offers a 32-bit float bit-perfect mode and Android confirms it; many USB DACs do not, in which case the panel says so. The EQ and the lamp's level reading do not run on this path. The proven 16-bit path is untouched when it is off.
- **No musical key detection.** Moods use loudness, dynamics, brightness, tempo, pulse, tags, time and habits only.
- **Lyrics search covers saved lyrics only** (sidecar files that were opened and lyrics fetched from LRCLIB).
- Sidecar lyrics and folder art outside Android's media index can only be read from folders you add with *Add a folder* on the rear panel.
- APE, WavPack, DSD playback and CUE sheets are not supported yet.

## Building

Push this folder to the `main` branch of the public GitHub repository. The workflow in `.github/workflows/build.yml` fetches the fonts and builds a debug APK; download it from the run's Artifacts section.

No signing keys or secrets are used. Each build is signed with a temporary debug key, so uninstall the previous build before installing a new one.
