# Ondelune

*music by moonlight* — a bit-perfect, vinyl-turntable music player for Android 14 and later, designed for the Galaxy Z Fold 7.

## What's new in v0.3

- **Nothing pulses with the music any more.** The level meters are gone everywhere (code, skins and settings) and the lamp only breathes slowly. Only the spinning record and the tonearm move with playback. The audio chain is the EQ alone, which passes samples untouched in bit-perfect mode.
- **Studio replaces DJ.** A calm brushed-steel studio deck with a real fader. If you used the DJ skin, Ondelune switches you to Studio and fetches it.
- **The record box opens the crate.** Tap the record box on the tabletop: it gives a soft tick, a warm glow lifts along its lid and the crate grows out of it. Swiping up still works everywhere, and the cover screen keeps swipe-up. Skins without a box get a small one drawn in code at the tabletop's right.
- **A volume control on every deck.** Each skin has its own: a **dial** (Midnight, Modern, Walnut) you turn with a circular drag, a **fader** (Studio) you slide, or a **crank** (Gramophone) you wind. A fine tick scale glows around it while you touch it, a quiet number shows the level, and every step clicks softly. It moves Android's media volume, never the samples, so bit-perfect output stays bit-perfect; the volume keys keep it in sync.
- **A new lower panel.** The deck takes the top 70% of the unfolded screen and the lower panel the rest: **Shelf**, **Crate**, **Tabletop** or **Glass**, each a solid piece of the skin's art. Sleeves stand on it with soft contact shadows (and a faint reflection on Tabletop and Glass); in Crate they sink behind the rim and the current one rises.
- **Look preview.** Pinch the deck with two fingers (or use *Look* on the rear panel's Look tab). The screen shrinks to a card: swipe it to try skins live, tap a chip for the shelf (unfolded) or the cover style (cover screen), tap the card to keep, tap outside or press Back to go back to what you had. Skins you have not downloaded show a small arrow; tap to fetch and apply.
- **Choose your shelf** is a new last step of the first-run setup.
- **Four cover-screen styles:** *Record* (a huge top-down record with the cover as its label), *Sleeve* (the default: the record slides out of a full-width sleeve, further while it plays), *Tonearm* (a macro of the skin's tonearm with three thin controls) and *Liner notes* (a small spinning record above typeset liner notes, including the real stream format such as `FLAC · 24-BIT · 96 KHZ`). All keep the same gestures.
- **Playlist import and export.** Import M3U/M3U8, PLS, XSPF and CSV (Exportify, generic title/artist sheets, YouTube Music/Takeout files with titles) from the crate's Playlists tab or *Import playlists…* on the rear panel. Each file gets a result card: "matched 47 of 52", the missing songs, **Keep** or **Discard**. Export one playlist from its page (*Export as M3U8*) or all of them at once (*Export all playlists…*). With *Find playlist files when syncing* on, playlist files in your music folders become Ondelune playlists by themselves and stay up to date when the file changes.

### How to use it

| You want to… | Do this |
|---|---|
| Open the crate | Tap the record box on the deck, or swipe up anywhere |
| Change the volume | Turn the dial, slide the fader or wind the crank on the deck (or use the volume keys) |
| Try another look | Pinch the deck, swipe the card, tap a chip, tap the card to keep |
| Pick the shelf or cover style without Look | Rear panel → Look → *Shelf* / *Cover style* |
| Import playlists | Crate → Playlists → *Import*, or rear panel → Library → *Import playlists…* |
| Export playlists | A playlist's page → *Export as M3U8*, or rear panel → Library → *Export all playlists…* |

Playlist matching tries, in order: the exact file path or content URI, the file name without extension, then the title and artist (accents, punctuation, "feat." and tags such as "(2011 Remaster)" or "[Live]" are ignored, any of several artists counts, and the duration breaks ties). YouTube Takeout files that only hold video ids say "No titles in this file".

## Version 0.2

### The deck
- **Unfolded:** a photo-real room drawn from the active skin. The record turns in perspective on the platter, with its album art in the label, a fixed sheen that shifts as you tilt the phone, and a lamp-coloured glint. The tonearm is drawn in code: it lifts and drops on a cue lever, travels with the music and returns to rest at the end.
- **Cover screen:** (v0.3: replaced by four styles, see above.) A small readout such as `24/96` opens the Output panel.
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
| `studio` | Studio |
| `gramophone` | Vintage Gramophone |

The app fetches them from `https://raw.githubusercontent.com/jangrahimanshu417-ctrl/Ondelune/main/skins/`, so **the repository must stay public and the branch must be `main`**. The constant is `SkinStore.BASE_URL`.

Each pack is a folder with `skin.json` (schema v2), `plate_unfolded.webp` (square room with an empty platter, only the arm's pivot tower, the lamp, the record box and the volume control), `lower_shelf.webp`, `lower_crate.webp`, `lower_tabletop.webp`, `lower_glass.webp` (1536×416 lower-panel art), `cover_backdrop.webp` and `cover_tonearm.webp` (1024×1536), `vol_sprite.png` (only for fader and crank skins: the moving part on transparency) and `preview.webp` (512×512). `skins/index.json` lists the packs and their files (`sizeBytes` are recomputed after the art is merged). Only `skin.json` and `plate_unfolded.webp` are required; any other missing file is drawn in code. Old v1 packs still load.

Art locations:
- `app/src/main/assets/skins/midnight/` — Midnight's `plate_unfolded.webp`, `plate_cover.webp`, `preview.webp` and `skin.json`
- `app/src/main/assets/common/vinyl_topdown.png` — the shared top-down record (1024 px, transparent outside the disc and in a label hole of 0.33 × the radius)
- `app/src/main/assets/skins_preview/<id>.webp` — bundled previews of the four downloadable skins (`modern`, `walnut`, `studio`, `gramophone`), shown before they are downloaded
- `skins/<id>/` — the downloadable packs

Missing art is never fatal: the app draws a gradient room, plinth, platter, record, record box and volume control from the skin's coordinates, rich gradients for the lower panel and the cover backdrop, and never leaves anything transparent.

## Fonts

Fonts are not stored in the repository. The CI workflow downloads them from the `google/fonts` repository (SIL Open Font License) into `app/src/main/assets/fonts/` before the build: Cormorant Garamond, Jost, Playfair Display, Oswald, IM Fell English and Caveat. If a download fails, the build still succeeds and the app falls back to the system serif and sans-serif.

## Sounds

The mechanical sounds and the music box are generated by `tools/gen_sounds.py` (Python and NumPy) as small 16-bit mono WAV files in `app/src/main/res/raw/`. Mechanical sounds never play while bit-perfect output is active.

## Known limits

- **Fade, not crossfade.** Songs fade out and the next fades in; they never overlap.
- **The hi-res float path is experimental.** It only becomes bit-perfect when your DAC offers a 32-bit float bit-perfect mode and Android confirms it; many USB DACs do not, in which case the panel says so. The EQ does not run on this path. The proven 16-bit path is untouched when it is off.
- **The deck's volume control moves Android's media volume.** With a USB DAC in bit-perfect mode, some DACs and phones ignore it or fix it at full level; set the level on the DAC then.
- **Playlist files outside Android's media index** (for example `.xspf` or `.pls` in a folder Android does not scan) are only found in folders you added with *Add a folder*.
- **No musical key detection.** Moods use loudness, dynamics, brightness, tempo, pulse, tags, time and habits only.
- **Lyrics search covers saved lyrics only** (sidecar files that were opened and lyrics fetched from LRCLIB).
- Sidecar lyrics and folder art outside Android's media index can only be read from folders you add with *Add a folder* on the rear panel.
- APE, WavPack, DSD playback and CUE sheets are not supported yet.

## Building

Push this folder to the `main` branch of the public GitHub repository. **GitHub Desktop is the easiest way:** *File → Add local repository…* (or clone the repository and copy this folder's contents into it), review the changes, write a short summary such as "v0.3", press *Commit to main*, then *Push origin*. Make sure deleted files (for example `LevelMeterProcessor.kt`, `M3u.kt` and the old `skins/dj/` folder) show up as deletions and are pushed too. The workflow in `.github/workflows/build.yml` fetches the fonts and builds a debug APK; download it from the run's Artifacts section.

No signing keys or secrets are used. Each build is signed with a temporary debug key, so uninstall the previous build before installing a new one.
