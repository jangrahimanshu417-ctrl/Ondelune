# Ondelune

*music by moonlight* — a sample-exact, vinyl-turntable music player for Android 14 and later, designed for the Galaxy Z Fold 7.

## What's new in v0.9

<!-- v0.9 A -->
### The room, the crate and smoothness
- **A Settings button.** A small coin in the top-right corner of every view (all portrait views and the unfolded room): a thin brass rim, three tiny faders and "Settings" beneath. Holding the wordmark still works. It hides while the music, Look or the settings are open and dims with the lamp at night.
- **Browse style moved to Look** (pinch the deck): *Room's choice*, *Music cards*, *Record crate* or *The wall*, next to the view and the shelf. Look also has the *Next-track slip* switch.
- **The hero crate.** One large crate with the front sleeve tipped towards you and the others behind it, their tops showing. The name of the front record or playlist is printed below the crate in the room's serif with a small caption ("Playlist · 24 songs", "Album · Artist"). It fades while you flip or riffle and comes back when the crate settles.
- **Lounge**, a fifth portrait view: the whole screen is the room, the deck low and wide, a quiet title, the seek line and three small buttons on the cabinet. It appears in Look and setup for rooms that have its art. Without the art it plays as *Full deck*.
- **Smoother browsing**, also with about 1,400 songs:
  - covers are decoded off the main thread at the size they are drawn, cached and shared, and fade in;
  - sleeves and frames draw a pre-rendered shadow;
  - the wall pans and the listening room scrolls by moving layers;
  - the room behind the browse screen and the settings is held as a still, so the blur is not recomputed on every frame.

**Skin art for v0.9 (all optional).**
- `portrait_lounge.webp` is an EMPTY full-height scene of about 1080×2340, and `night_lounge.webp` is its night.
- In `skin.json`, `"portrait":{"lounge":{…}}` takes the same keys as `"full"`: `plate`, `imageW`, `imageH`, `platter`, `armBase`, `armTop`, `lamp`, `recordBox`, `volume` and `jewel`. `"night":{"lounge":{"poolX","poolY","poolR"}}` gives its night pool.
- `"browse":{"crate":{"phone":{…,"labelY":0.78},"unfolded":{…,"labelY":0.80}}}` sets the centre line of the name printed below the crate. It is a fraction of the plate's height and must be below `frontY`.

### Your listening: the Year, the needle, the light and the slip
<!-- v0.9 B -->
- **The Ondelune Year.** Open it from Settings › Library (or Care). It is a recap in seven quiet scenes:
  1. a record slides out of a cream sleeve, pressed for you;
  2. the hours you listened, written in gold ink;
  3. your record of the year, settling on a shelf and turning;
  4. your top five songs, handwritten;
  5. the hour you listen most ("A 1 a.m. listener"), with the room lit to match;
  6. your artist and the records new to your shelf;
  7. a framed print you can save (Pictures/Ondelune) or share.
- **Moving through the Year.** Choose *This year*, *This month* or *All time* on the first scene. Tap the right side for the next scene and the left side to go back; Back closes it.
- **Sample data.** Long-press the title, or tap *Preview with sample data* when your history is still short.
- **The Year's music.** Real years play their songs softly through the player:
  - each song fades in to at most 85% of your own volume, and nothing ever plays louder than you set it;
  - in Ondelune Direct and in the car the Year stays silent;
  - when you close it, your queue and position come back, paused.
- **Listening history.** Ondelune now keeps its own listening history on the phone (`listen_history.db`, private to the app).
  - A play counts after half the song or 30 seconds, whichever comes first, counting only time actually played (paused time does not count).
  - Settings › Care sets the name on the label and can clear the history after you confirm.
- **Needle drop.** Touch the tonearm and the camera glides in toward the record.
  - Drag the arm across the grooves: a brass plate shows "2:41 / 4:58", a warm arc lights the groove under the needle, and you feel a tick every 10 seconds.
  - Release: the needle lowers with its soft drop, the music jumps there (and plays), and the camera glides back out.
  - Drag the arm off the record to cancel.
  - It works in every deck view (Close-up, Full deck, Table, Lounge, and unfolded). With Remove animations, the camera stays still.
- **Light that follows your hand.** With *Tilt effects*, the record's sheen swings wider and a soft glint glides over the grooves as you tilt the phone.
  - The sensor runs at 30 Hz and is smoothed at the screen's own rate.
  - It sleeps whenever the app is paused, the room is covered, Remove animations is on, or Battery saver is on.
- **Record wear.** Records you love show it:
  - from 10, 25 and 50 plays, a softer, warmer sheen, fine scuffs that turn with the record, and a glossier label;
  - on the browse sleeves, worn corners and a ring rubbed through the sleeve;
  - the play counts kept since v0.2 count too.
- **Next-track slip.** A small paper note on the table reads "Next · …" with the artist.
  - On each track change it slides away and the new one springs in. Tap it for the queue.
  - It hides in the lamp's night, while browsing, and when nothing comes next.
  - It sits wherever the table is free in each view, and is not shown when no spot is free.
  - Turn it off in Look or Settings › Room (*Next-track slip*).
- **Optional art.** These files may sit in a room's folder or in `app/src/main/assets/recap/`: `sleeve_plain.webp` (the Year's cream sleeve, square), `velvet_dark.webp` (the Year's backdrop, drawn to cover the screen) and `paper_slip.png` (the slip's paper, stretched to 176×52 dp). Without them, each is drawn in code.

## What's new in v0.8

### The record is the only door to your music
- **Touch the record box** (or swipe up) and your music opens full screen, growing out of the box with a soft dissolve, in one of three styles. Settings are now settings only.
- **Browse style** (Settings › Room): *Room's choice* (the default), *Music cards*, *Record crate* or *The wall*. With Room's choice, Midnight, Studio and Modern open the cards; Kissa, The Study and the Gramophone the crate; Salon and Noir the wall. A room pack can choose its own (`skin.json` `"browse":{"style":…}`).
- **Music cards.** The Concierge carousel again (the same 3D turn, tick and snap), in deep lacquer with a gold hairline, so music never looks like settings: Recent, Artists, Albums, Playlists, Songs, Genres, Folders and Smart lists, each with a live face (a fan of real covers, an engraved medallion, tiny framed playlists, a record, the last cover you played) and a count in small caps. Tap the centre card and it grows into its page: a gold-hairline title, an engraved row of sections (swipe the title for the next one), sleeves in thin gold frames (2 across on phones, 4 unfolded) or an engraved directory with dotted leaders.
- **Record crate.** Sleeves stand in the room's crate, the back ones higher and smaller with their top edges showing, cut by the crate's front panel. Pull down to flip: the front sleeve tips towards you and falls away, with a soft riffle tick; fling to riffle through many, touch a top edge further back to jump there, or use the small A–Z rail in a big library. A brass strip above names the sections: Albums, Recent and Playlists fill the crate; Artists, Genres, Folders, Songs and Smart lists open an engraved directory card, and choosing an artist, a genre or a folder fills the crate with its records. Until the room's crate art is downloaded, a dark-wood crate is drawn in code.
- **The wall.** Your playlists first, then your favourite and most-played records, hung salon-style in mixed sizes under brass picture lights, in the room's own frames (gilt, black lacquer, walnut or slim chrome), each with a small caption. Pan sideways for more. Brass plaques on the ledge (Albums, Artists, Genres, Folders, Songs, and More or Recent, Playlists and Smart lists) open the engraved directory panel over the dimmed wall.
- **The sleeve pull.** Opening a record from any style pulls its sleeve forward; the record slides out of its top (and turns while that album plays) and the cream liner notes list every track with dotted leaders, times and hi-res badges, with Play, Shuffle, Queue and More. Long albums scroll. On phones the notes sit below the sleeve, unfolded beside it. Playlists and smart lists open their liner notes from the listening room as before.
- Search (the engraved magnifier), the queue, *Hi-res only*, and holding anything for its menu are everywhere. Playlist creation, smart lists (new, edit, delete), import and the listening room live in the Playlists and Smart lists sections. The browse screen no longer closes by itself after a few idle seconds, and at night (Suite, Candlelit) it dims with the room.

### Art for skins
Optional `crate_phone.webp` and `wall_phone.webp` (1080×2340, the phone and cover screen) and `crate_unfolded.webp` and `wall_unfolded.webp` (about 2184×1968, the unfolded screen): an EMPTY crate, an EMPTY wall. They are drawn to cover the screen (centred; the crate slightly low). `skin.json` gains an optional `"browse"` object, all fractions of the image's own width (x) and height (y): `{"style":"cards|crate|wall", "crate":{"phone":{"innerL":…,"innerR":…,"backY":…,"frontY":…},"unfolded":{…}}, "wall":{"phone":{"top":…,"bottom":…,"ledgeY":…},"unfolded":{…}}, "ink":"#hex"}`. A plate is used only with its measurements.

## What's new in v0.7

### The rooms of the house (settings and playlists)
- **Settings as Concierge Cards.** Every way into the old rear panel (hold the wordmark, the crate's *Settings* tile) now opens a full-screen deck of five letterpress cards over the softly blurred, dimmed room: **Sound**, **Room**, **Library**, **Lyrics** and **Care**, each with an engraved icon in the room's metal and a one-line summary ("Pure Direct · 60% ceiling", "Midnight · Close-up · Gallery Rail"…). Swipe: the cards turn on an arc in perspective with a tick for each one; tap the centre card and it grows into its page. Swipe a page's title sideways for the neighbouring section; Back returns to the cards, then to the room. Every former row is there: the path, engine and DAC ceiling, EQ, fades, sleep, the Sound report, the collapsible output details, the new *Signal certificate* and Android Auto (Sound); theme, view, shelf, lamp, warmth, *Room follows the clock*, tilt, haptics, mechanical sounds, title size and screen (Room); folders, sync, playlists, import and export, smart lists and the mood engine (Library); lyrics sources and caches (Lyrics); backup, *Replay intro*, *Run setup again* and About (Care). Toggles read right = on. The flip to the deck's back is gone.
- **The listening-room wall.** Playlists (Crate › Playlists or Smart lists, or Settings › Library) now hang as framed sleeves on a gallery wall in your room's material, each under its own brass picture light with an engraved name plate and "12 songs · 48 min", in sections *Playlists*, *Smart lists* and *Imported*. The wall drifts a little slower than the frames as you scroll. *＋ New playlist* and *＋ New smart list* are empty frames; hold a frame for Play, Shuffle, Rename or reorder, Cover photo, Export and Delete.
- **Liner notes.** Tap a frame: it lifts off the wall towards you, the room dims, and a cream paper card of liner notes rises beneath it, with brass *Play* and *Shuffle* plaques, old-style track numbers, dotted leaders, hi-res badges and real durations. The song playing from this list wears a small gold crescent. Tap a line to play from there ("Playing from" follows); hold it for the song menu, and in a playlist a handle appears to drag the line to a new place. The frame shrinks as you scroll; Back puts it back on the wall. Albums opened from the crate use the same liner notes under a framed cover.
- **Hi-res only.** A chip at the top of the crate's Albums, Artists and Songs.

### The hi-fi (proof, badges, tilt, time of day, widget)
- **Signal certificate.** In Ondelune Direct, the *Signal certificate* button (Settings › Sound) listens to 8 seconds of exactly what is handed to the DAC (the packed bytes, copied after they enter the USB ring, never touching the stream), then decodes the same stretch of the file again with the phone's own integer decoder, packs it the same way and compares every byte, with SHA-256 of both. Only an identical window, with the DAC's clock read back and no USB errors or underruns, earns the **Bit-perfect ✓** seal on a cream *Certificate of Pressing* you can share as a PNG. Otherwise it says exactly what differed. Lossless files only. FLAC is re-decoded by Ondelune's own integer FLAC decoder (exact times from the frame headers, so 24-bit FLAC no longer depends on the phone's decoder or its seeking); other formats, and FLAC as a fallback, use the phone's integer decoder (every integer encoding is tried, near the expected time and then once from the very start). The stretch is looked for within ±6 s, anchored at several points of the capture; when it is not identical the certificate says where it aligned, how many frames differ and by how many LSBs (or that it could not be located). On the Android path it shows honestly why that path is not bit-perfect (the mixer, and the HQ resampler when it is working).
- **Hi-res badges.** The library now reads MediaStore's bit depth, sample rate and bitrate. A tiny engraved plaque shows "24/96" in the skin's metal for hi-res (lossless with 24 bits or 88.2 kHz and more), a quieter silver one for 16-bit lossless and an outline for lossy files ("Lossy 320"). It sits on the centre sleeve of the lower panel and next to the artist in the now-playing line.
- **Tilt-reactive light.** With *Tilt effects* on, the record's groove sheen, its glint and rim, the tonearm's and the knob's highlights move as you tilt the phone (±25°, smoothed), and the plate shifts a few pixels against the deck. A held angle slowly becomes the new centre. Off with Remove animations; the sensor runs only while the room is on screen.
- **Room follows the clock** (on by default). Morning is cooler and softer with a faint window streak, golden hour warm with a low streak across the table, evening about a third of the way to the night plate with a warmer lamp, late night about 60%. Changes fade over 20 seconds. The lamp always wins: *Lights on* shows the time-of-day light, Suite and Candlelit go to night as before.
- **Home-screen widget: Ondelune · Turntable.** 4×2 (sleeve, record, title, previous / play-pause / next) or 2×2 (record and play/pause). The record turns while the music plays (12 frames rendered once per album); paused, nothing moves, and there are no periodic updates.

## What's new in v0.6.1
- **Haptics you can feel.** Ondelune now plays its ticks and clicks itself through the vibrator (crisp composition primitives where the motor has them), because One UI often ignored the subtle system constants. They follow your touch-vibration strength.
- **Rooms update themselves on Wi-Fi.** When a downloaded room changes in the repository (new art, fixes), Ondelune fetches it again quietly on an unmetered network and the open room reloads its art.
- **A hotel-night lamp.** Tap the lamp once for **Suite**: over about 1.2 s the room cross-fades to its own night plate (the same room relit, so nothing moves) while the record, the arm, the sleeve, the volume control and the pilot light take on the night's warm, dimmer light; the record keeps its sheen and the glints in its grooves, and a few very faint motes drift in the lamp's pool. Tap again for **Candlelit**: the room deepens towards the lamp in the skin's own shadow colour, the pool turns a little more amber and the bulb breathes like a candle. A third tap turns the lights back on. The lower panel dims (to about 55%, then 42%) and stays fully usable. Double-tap still changes the light's colour (it now tints the pool and the candlelight), and holding the lamp still sets the sleep timer. Rooms without night art get a night made in code (a soft cool relight with a warm pool at the lamp); the minimal views dim gently. With *Remove animations* on, the steps simply cut. The lamp always starts lit.
- **Room pilot lights.** The jewel became a small object that belongs to each room: a moon-phase window in brass (Midnight), a pinhole behind frosted acrylic (Modern), a brass recording lamp (Studio), a caged brass lamp (Gramophone), a cut-crystal octagon in a Deco bezel (Salon), a glowing valve (Kissa), a green enamel lamp in bakelite (The Study) and a hairline slit in steel (Noir). The path shows in the quality of its light: cool **moonlight** for pure Direct, warm **lamplight** for Android, and lamplight with a slow pearly **shimmer** for Android + Samsung sound; dimmer when paused. Tap and hold work as before.
- **The dead-wax etching.** The easter egg (spin the paused record backwards one and a half turns) is now a small scene: the room drops to candlelight, the camera moves in until the record's run-out fills the screen, and a raking light sweeps across it once, revealing a hand-etched inscription in the dead wax and a matrix number opposite. Tap, play or Back to return. With *Remove animations* on, the etching simply fades in.

### Night art for skins
Each pack can add `night_unfolded.webp` (matching `plate_unfolded.webp`) and `night_full.webp`, `night_close.webp`, `night_table.webp` (matching the portrait plates, 1080×1560): the same empty scenes relit at night with identical geometry. `skin.json` gains an optional `"night"` object giving each plate's lamp pool as fractions of the plate (`poolR` of its width): `{"unfolded":{"poolX":…,"poolY":…,"poolR":…},"full":{…},"close":{…},"table":{…}}`, and an optional `"pilot"` string to choose another pilot-light style. Every night file is optional.

## What's new in v0.6
- **A new portrait screen** for phones, the Fold's cover screen and split screen, in five views: **Close-up** (the default: a cinematic close-up of the deck), **Full deck**, **Table** (straight down onto the table, the sleeve lying beside the platter), **Minimal record** and **Minimal album**. The heroes keep the spinning record, the tonearm, the lamp, the record box and the skin's own volume control, with your chosen lower style below (about a third of the screen) and the seek line on the seam. The minimal views have a big record or album cover, the seek line, three buttons and a slim arc volume. Choose the view in the new setup step *Choose your view*, in Look (the *View* chips) or on the rear panel. The old cover-screen styles (Record, Sleeve, Tonearm, Liner notes) are retired; a saved one becomes Close-up. Skins without portrait art get a drawn scene in their colours.
- **Lyrics from the wordmark.** Tap "Ondelune" (on every screen) and the room dims while the words fade in: the current line larger and glowing, synced lines scrolling by themselves (tap one to jump there), plain lyrics scrolling by hand. Tap again, or Back, to close. Lyrics embedded in the file (FLAC/Ogg "LYRICS", MP3 USLT/SYLT, M4A) now come first, then .lrc/.txt files beside it, then saved and online lyrics; *Search online* asks LRCLIB once more.
- **A real lights-down.** Tap the lamp: the room darkens while a warm pool of light stays on the deck, the bulb breathes softly, dust drifts in the light and glints ride the grooves. The lower panel dims but stays usable. With *Remove animations* on, the dim is still. Double-tap still changes the light's colour; hold for the sleep timer.
- **The jewel pilot light** on the plinth shows the sound path: green for pure Direct, amber for Android, soft blue for Android + Samsung sound, dimmer when paused. Tap it for a whisper such as "Pure Direct · 24-bit · 96 kHz → Dawn Pro 2"; hold it for the output panel.
- **Android + Samsung sound:** a third choice on the DAC card and in the output panel. It is the Android path with Samsung's own effects (Dolby Atmos, Adapt Sound) welcome, and a button to open Samsung's sound settings. Ondelune cannot see whether those effects are on, so it never claims they are. The card remembers your last choice for each DAC.
- **A new app icon**, with a themed (monochrome) version.
- **Android Auto** (see below).

### Android Auto
Ondelune appears in Android Auto with four tabs: **Playlists** (your playlists and smart lists, as a grid with cover collages), **Recently played** (with *Shuffle all* first), **Albums** (A–Z, with covers) and **Artists**. Tap an album or list to see its songs, or play it whole; a song plays its album (or list) from there, and the phone shows the same "Playing from". Voice works too ("Play Clair de Lune on Ondelune"); "Play music on Ondelune" resumes the queue or shuffles everything. Shuffle and Repeat (off, all, one) sit beside the transport in the car and in the notification. While the car is connected, Ondelune plays through Android (Studio), never Direct, and the lamp stays up; Direct and your engine come back afterwards. Nothing starts playing by itself when the car connects.

**Installed outside the Play Store?** Android Auto hides such apps until you allow them: open Android Auto's settings on the phone, tap *Version* ten times to unlock the developer settings, open them (⋮ menu) and turn on **Unknown sources**. Then, in Android Auto's settings, open **Customize launcher** and tick Ondelune.

The car's highlights use Midnight's gold (Android Auto reads them from the app's fixed theme); the artwork, titles and buttons are the same in every room.

### Skin art for the portrait screen
Each pack can add `portrait_full.webp`, `portrait_close.webp`, `portrait_table.webp` (1080×1560, an empty scene), `portrait_minimal.webp` (1080×2340) and, for fader and crank skins, `vol_sprite_portrait.png`, described by a `"portrait"` object in `skin.json` (and `"unfolded.jewel"` for the jewel in the unfolded room). The `cover_backdrop.webp`, `cover_tonearm.webp` and `plate_cover.webp` files are no longer used.

## What's new in v0.5.2
- **Fixed first-run setup:** you can now choose any room (not only Midnight). Tap a room's card to use it; one that isn't downloaded yet is fetched and put into use when ready, and the button reads "Continue with <room>". Setup also resumes at the step you reached.
- Salon Deco, Kissa, The Study and Noir Marble are listed even before the online catalogue loads.

## What's new in v0.5.1
- **Hearing safety for the DAC volume (Direct).** The volume keys and any system volume request now move the DAC one small step (about 2 dB) at a time, measured from the DAC's real current level, so the DAC's own buttons are respected. A system request can never jump the level. Upward steps are rate-limited.
- **Volume ceiling,** default 60% (about 24 dB below the DAC's maximum), adjustable in the output panel: 50, 60, 75, 90 or 100%.

## What's new in v0.5
- **Studio path for every Android output** (phone speaker, Bluetooth, wired, a USB DAC when not Direct). Ondelune decodes with FFmpeg in full resolution, resamples once with its own HQ resampler (polyphase Kaiser sinc, flat to 0.91 × Nyquist, ≥ 120 dB stopband, measured THD+N about −149 dB) to Android's own mixer rate for the route (so the mixer never resamples a second time), and hands Android 32-bit float, so 24-bit files are not truncated. Matching rates pass untouched. An EQ boost gets automatic headroom (it can never clip); a safety limiter only acts above 0 dBFS. Fades are a smooth gain inside Ondelune; the player volume stays at 100% and volume stays with the phone. The phone's own decoders are never asked for float.
- **Classic 16-bit (compatibility)** in the output panel keeps v0.4.1's integer chain. If Studio cannot start, Ondelune switches to Classic by itself and says so in the panel and the Sound report.
- **A truthful line**, e.g. "FLAC 16-bit · 44.1 kHz → Ondelune HQ resampler → 48 kHz float → Android mixer → Phone speaker". The output panel and the Sound report show the engine, decoder, input, output rate, resampler, EQ pre-gain and the route.
- **One-time tips:** the best Bluetooth codec settings (LDAC, 990 kbps) and, on the speaker, turning off Dolby Atmos and Adapt Sound for fair comparisons.
- **One calm track change:** every change is a quiet dissolve: the arm lifts a touch, the label and the groove sheen cross-fade over about 700 ms while the platter turns, and the arm settles. Fast skips retarget the fade; the music never waits. The *Record change* setting is gone.
- **A sleek seek line** on the seam under the tabletop: a 1 px line with tiny times; touch it and it grows to 2 dp with a glowing thumb and a preview time. Tap anywhere to seek, or drag and release. Vertical swipes still open the crate.
- **Five lower-panel styles:** **Gallery Rail** (new, the default: sleeves hang on fine wires under brass picture lights and swing gently as you swipe), **Velvet Drawer** (new: velvet slots, the centre sleeve lifts with its record peeking out), **Carousel** (new: sleeves stand on a gold arc, turned in perspective, mirrored below), **Shelf** and **Smoked glass**; Crate and Tabletop are retired (a saved choice becomes Gallery Rail).

## What was new in v0.4.1
- **Fixed: distorted 16-bit playback** on the speaker, earphones and the DAC. The phone's built-in decoders returned bad float audio for 16-bit files. The Android path now uses the proven 16-bit integer chain, and Ondelune Direct decodes with FFmpeg (exact for 16- and 24-bit sources).
- Direct now uses one DAC format for everything: the widest 24/32-bit setting, with 16-bit samples placed bit-exactly inside it.
- Earlier safe-start chime answers are reset once, so the check runs again on the new format.

## What's new in v0.4

- **Ondelune Direct — our own USB audio driver,** like HiBy's USB Exclusive. Ondelune claims the DAC, reads its UAC1/UAC2 descriptors, sets its clock to each file's own rate (44.1 and 48 kHz families up to 384 kHz), reads it back, and streams isochronous USB itself from a small native library. Samples are packed exactly (float from an N-bit file becomes round(f × 2^(N−1)), left-justified, little-endian) with no resampling, gain, dither, EQ, fades or limiter. Volume is the DAC's own hardware volume, from the deck's control and the phone's volume keys.
- **Hearing safety first.** The v0.3 bit-perfect routes are gone, and any mixer preference they left is cleared. Every time a DAC connects, its level starts at 30% (Direct: the DAC's hardware volume; Android path: media volume capped at 30%). Any USB error, stall or unplug stops the stream and pauses playback.
- **Safe start.** The first time a DAC plays a format family in Direct, a card asks you to hold the earphones a few centimetres away and plays a soft 880 Hz chime (−20 dBFS, 1.2 s) at 30% DAC volume (about −42 dB). *Clean chime* trusts that DAC and format; *Play again* repeats it; *Noise* stops at once, marks the format as bad, returns to the Android path and offers the Sound report.
- **Connect like HiBy.** Plug in the DAC and Android asks "Open Ondelune to handle …?". Ondelune then shows a small card: *Play direct · purest* or *Use Android*, every time.
- **A truthful signal path** in the output panel, e.g. "FLAC 24-bit · 96 kHz → Dawn Pro 2 · 24-bit · 96 kHz · untouched", built only from values the DAC read back, plus live counters (underruns, URB errors, feedback). A clean session shows 0 underruns and 0 errors.
- **Sound report** (output panel and rear panel): the phone, the DAC's descriptors, rates, volume range, chosen alt setting, the file, the path, counters, errors and Android's mixer list, copied as text and ready to share.
- **Android path:** float output when the EQ is flat, so hi-res files keep their bits; the 16-bit EQ chain when the EQ is on. (v0.5: replaced by the Studio path.)
- **Seek hairline** above the transport (and on the Record and Sleeve cover styles, retired in v0.6): faint until touched, then a 2 dp line with a glowing thumb and live time; it seeks on release. (v0.5: moved to the seam as the seek line.)
- **Playing from.** Start an album, a playlist or a smart list and the shelf shows just its tracks, in play order (shuffle included), under an engraved "Playing from · …" tag. Tap the tag to see the whole library again; it survives restarts.
- **Record change, four ways.** (v0.5: only the quiet dissolve remains.)
- **Opus** (`.opus` and Opus in `.ogg`) files are found and play.
- **The 70s Walnut skin was retired.** If you used it, Ondelune switches to Midnight and deletes its downloaded files.

### How Direct works
1. Choose *Play direct* on the connect card (or *Direct* in the output panel). Ondelune claims the DAC's audio interfaces, so Android and other apps stop using it until you choose *Use Android* or unplug it.
2. For each track Ondelune picks the best alt setting (a 32-bit slot for hi-res; an exact 16-bit alt for 16-bit files when there is one), sets and reads back the clock, and streams. Same-format tracks stay gapless; a change of rate or format drains, pads with silence and re-locks the DAC.
3. A track the DAC cannot play at its own rate is never resampled in Direct: it plays through the Android path (v0.5: the Studio path) with a clear note, and Direct comes back for the next track.
4. Asynchronous DACs are followed through their feedback endpoint, with about 12 ms of URBs in flight, a 500 ms ring buffer, an urgent-audio streaming thread and a partial wake lock while streaming.

## What was new in v0.3

- **Nothing pulses with the music any more.** The level meters are gone everywhere (code, skins and settings) and the lamp only breathes slowly. Only the spinning record and the tonearm move with playback. The audio chain is the EQ alone, which passes samples untouched in bit-perfect mode.
- **Studio replaces DJ.** A calm brushed-steel studio deck with a real fader. If you used the DJ skin, Ondelune switches you to Studio and fetches it.
- **The record box opens the crate.** Tap the record box on the tabletop: it gives a soft tick, a warm glow lifts along its lid and the crate grows out of it. Swiping up still works everywhere, and the cover screen keeps swipe-up. Skins without a box get a small one drawn in code at the tabletop's right.
- **A volume control on every deck.** Each skin has its own: a **dial** (Midnight, Modern) you turn with a circular drag, a **fader** (Studio) you slide, or a **crank** (Gramophone) you wind. A fine tick scale glows around it while you touch it, a quiet number shows the level, and every step clicks softly. It moves Android's media volume, never the samples, so bit-perfect output stays bit-perfect; the volume keys keep it in sync.
- **A new lower panel.** The deck takes the top 70% of the unfolded screen and the lower panel the rest: **Shelf**, **Crate**, **Tabletop** or **Glass**, each a solid piece of the skin's art. Sleeves stand on it with soft contact shadows (and a faint reflection on Tabletop and Glass); in Crate they sink behind the rim and the current one rises. (v0.5: Crate and Tabletop are replaced by Gallery Rail, Velvet Drawer and Carousel.)
- **Look preview.** Pinch the deck with two fingers (or use *Look* on the rear panel's Look tab). The screen shrinks to a card: swipe it to try skins live, tap a chip for the shelf (unfolded) or the cover style (cover screen), tap the card to keep, tap outside or press Back to go back to what you had. Skins you have not downloaded show a small arrow; tap to fetch and apply.
- **Choose your shelf** is a new last step of the first-run setup.
- **Four cover-screen styles:** *Record* (a huge top-down record with the cover as its label), *Sleeve* (the default: the record slides out of a full-width sleeve, further while it plays), *Tonearm* (a macro of the skin's tonearm with three thin controls) and *Liner notes* (a small spinning record above typeset liner notes, including the real stream format such as `FLAC · 24-BIT · 96 KHZ`). All keep the same gestures.
- **Playlist import and export.** Import M3U/M3U8, PLS, XSPF and CSV (Exportify, generic title/artist sheets, YouTube Music/Takeout files with titles) from the crate's Playlists tab or *Import playlists…* on the rear panel. Each file gets a result card: "matched 47 of 52", the missing songs, **Keep** or **Discard**. Export one playlist from its page (*Export as M3U8*) or all of them at once (*Export all playlists…*). With *Find playlist files when syncing* on, playlist files in your music folders become Ondelune playlists by themselves and stay up to date when the file changes.

### How to use it

| You want to… | Do this |
|---|---|
| Browse your music | Tap the record box on the deck, or swipe up anywhere (v0.8: cards, crate or wall, see Settings › Room › *Browse style*) |
| Show the lyrics | Tap the "Ondelune" wordmark (or swipe in from the right edge) |
| Change the volume | Turn the dial, slide the fader or wind the crank on the deck (or use the volume keys) |
| Try another look | Pinch the deck, swipe the card, tap a chip, tap the card to keep |
| Pick the shelf or the portrait view without Look | Settings (hold the wordmark) → Room → *Shelf* / *View* |
| Import playlists | Record box → Playlists → *Import…*, or Settings → Library → *Import playlists…* |
| Export playlists | Hold a frame on the wall → *Export as M3U8*, or Settings → Library → *Export all playlists…* |

Playlist matching tries, in order: the exact file path or content URI, the file name without extension, then the title and artist (accents, punctuation, "feat." and tags such as "(2011 Remaster)" or "[Live]" are ignored, any of several artists counts, and the duration breaks ties). YouTube Takeout files that only hold video ids say "No titles in this file".

## Version 0.2

### The deck
- **Unfolded:** a photo-real room drawn from the active skin. The record turns in perspective on the platter, with its album art in the label, a fixed sheen that shifts as you tilt the phone, and a lamp-coloured glint. The tonearm is drawn in code: it lifts and drops on a cue lever, travels with the music and returns to rest at the end.
- **Cover screen:** (v0.3: replaced by four styles, see above.) A small readout such as `24/96` opens the Output panel.
- **Tabletop:** half-fold the phone and the deck glides into the top half, with the controls and sleeves below. Changing posture never stops the record.
- **Gestures:** drag the record to scrub, flick it left or right for the next or previous song, pull down for search, swipe up for the crate, hold the record for the queue, swipe in from the right edge for lyrics.
- **The lamp:** tap for *Lights down* (v0.6.1: Suite, then Candlelit, then lights on), double-tap to change its warmth (amber, candle, moonlight), hold it for the sleep timer (15, 30, 45, 60 minutes or the end of the album). While the timer runs the lamp dims; at the end the music fades (Android path), the arm returns and the lamp clicks off. Skins without a lamp offer the same through a small glow dot.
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
- **Ondelune Direct** and **Android** paths (since v0.4; the old Bit-perfect/Enhanced switch is gone), with an Output panel that explains what reaches the DAC and why.
- **Android path only:** a 10-band graphic EQ, a parametric EQ with up to ten bands and a pre-amp, AutoEQ `ParametricEQ.txt` import, automatic pre-gain headroom and a gentle fade between songs. In Direct every tool is bypassed and the samples pass through untouched.

### Lyrics
Sidecar `.lrc` or `.txt` files first, then [LRCLIB](https://lrclib.net) on Wi-Fi (can be turned off). Synced lines glow one by one on the back of the dust cover; tap a line to jump there.

### The rear panel (v0.7: Settings)
Long-press the wordmark (on every screen since v0.6) or use the crate's *Settings* tile. (Until v0.7 the deck turned around to show its back: Library, Audio, Look, Lyrics & art and Backup; v0.7 replaces it with the Concierge Cards, see above.) Backup exports everything (playlists, smart lists, statistics, favourites, moods, EQ and settings) to one `.ondelune.json` file and restores it.

## Skins

Midnight is built in. More are downloaded on demand from this repository; any id listed in `skins/index.json` appears in the gallery:

| id | name |
|---|---|
| `modern` | Modern Audiophile |
| `studio` | Studio |
| `gramophone` | Vintage Gramophone |

The app fetches them from `https://raw.githubusercontent.com/jangrahimanshu417-ctrl/Ondelune/main/skins/`, so **the repository must stay public and the branch must be `main`**. The constant is `SkinStore.BASE_URL`.

Each pack is a folder with `skin.json` (schema v2), `plate_unfolded.webp` (square room with an empty platter, only the arm's pivot tower, the lamp, the record box and the volume control), `lower_gallery.webp`, `lower_drawer.webp`, `lower_carousel.webp`, `lower_shelf.webp`, `lower_glass.webp` (1536×416 lower-panel art with no sleeves, wires or lamps; `skin.json` gives each style's lines as fractions of the strip height: `railY`; `floorTop`, `floorBottom`, `frontY`; `baseY` and `arcRise`), the v0.6 portrait art (`portrait_full.webp`, `portrait_close.webp`, `portrait_table.webp`, `portrait_minimal.webp`, optional `vol_sprite_portrait.png`), the optional v0.6.1 night plates (`night_unfolded.webp`, `night_full.webp`, `night_close.webp`, `night_table.webp`, with their pools in `skin.json` `"night"`), `vol_sprite.png` (only for fader and crank skins: the moving part on transparency) and `preview.webp` (512×512). `skins/index.json` lists the packs and their files (`sizeBytes` are recomputed after the art is merged). Only `skin.json` and `plate_unfolded.webp` are required; any other missing file is drawn in code. Old v1 packs still load.

Art locations:
- `app/src/main/assets/skins/midnight/` — Midnight's `plate_unfolded.webp`, lower art, portrait art (v0.6), `preview.webp` and `skin.json`
- `app/src/main/assets/common/vinyl_topdown.png` — the shared top-down record (1024 px, transparent outside the disc and in a label hole of 0.33 × the radius)
- `app/src/main/assets/skins_preview/<id>.webp` — bundled previews of the downloadable skins, shown before they are downloaded
- `skins/<id>/` — the downloadable packs

Missing art is never fatal: the app draws a gradient room, plinth, platter, record, record box and volume control from the skin's coordinates, rich gradients for the lower panel and the cover backdrop, and never leaves anything transparent.

## Fonts

Fonts are not stored in the repository. The CI workflow downloads them from the `google/fonts` repository (SIL Open Font License) into `app/src/main/assets/fonts/` before the build: Cormorant Garamond, Jost, Playfair Display, Oswald, IM Fell English and Caveat. If a download fails, the build still succeeds and the app falls back to the system serif and sans-serif.

## Sounds

The mechanical sounds and the music box are generated by `tools/gen_sounds.py` (Python and NumPy) as small 16-bit mono WAV files in `app/src/main/res/raw/`. Mechanical sounds never play while Ondelune Direct is active.

## Known limits

- **Fade, not crossfade.** Songs fade out and the next fades in; they never overlap. Pausing has no extra fade of its own (Android ramps the pause).
- **Direct needs a UAC1 or UAC2 DAC with a PCM Type I stereo output.** DACs without a feature-unit volume are set with their own buttons. MP3/AAC end padding is not trimmed in Direct (a few milliseconds of decoder silence between lossy tracks).
- **The deck's volume control** moves the DAC's hardware volume in Direct and Android's media volume on the Android path.
- **Playlist files outside Android's media index** (for example `.xspf` or `.pls` in a folder Android does not scan) are only found in folders you added with *Add a folder*.
- **No musical key detection.** Moods use loudness, dynamics, brightness, tempo, pulse, tags, time and habits only.
- **Lyrics search covers saved lyrics only** (sidecar files that were opened and lyrics fetched from LRCLIB).
- Sidecar lyrics and folder art outside Android's media index can only be read from folders you add with *Add a folder* on the rear panel.
- APE, WavPack, DSD playback and CUE sheets are not supported yet.

## Building

Push this folder to the `main` branch of the public GitHub repository. **GitHub Desktop is the easiest way:** *File → Add local repository…* (or clone the repository and copy this folder's contents into it), review the changes, write a short summary such as "v0.4", press *Commit to main*, then *Push origin*. Make sure deleted files (for v0.6: `app/src/main/java/com/ondelune/player/ui/CoverStyles.kt`, Midnight's `cover_backdrop.webp`, `cover_tonearm.webp` and `plate_cover.webp` in `app/src/main/assets/skins/midnight/`, and the same retired cover files in `skins/<id>/`) show up as deletions and are pushed too; `ondelune-delete.txt` lists them all, and the workflow removes them when it unpacks an update zip. CoverStyles.kt must be gone, or the build fails. The workflow in `.github/workflows/build.yml` installs NDK 27.2.12479018 and CMake 3.22.1, fetches the fonts and builds a debug APK (arm64-v8a only); download it from the run's Artifacts section.

No signing keys or secrets are used. Each build is signed with a temporary debug key, so uninstall the previous build before installing a new one.
