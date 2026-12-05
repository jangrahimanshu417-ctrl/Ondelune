# Ondelune

A bit-perfect, vinyl-style music player for Android 14 and later, designed for the Galaxy Z Fold 7.

## Version 0.1 (first preview)

What works in this build:

- Plays music from phone storage, SD card and USB drives: FLAC, WAV, ALAC, MP3, AAC/M4A, OGG Vorbis and Opus.
- A turntable that spins up and slows down like a real deck, with a tonearm that travels across the record as the track plays.
- Drag the record with your finger to scrub through the track; tap the deck to play or pause.
- Live VU meters that read the real audio level without touching the signal.
- Light reflections on the vinyl that move as you tilt the phone.
- Swipeable album sleeves with the record sliding out of the centred sleeve; press and hold a sleeve to peek at its track list.
- Albums and Tracks views.
- Four turntable skins: Modern Audiophile, 70s Walnut, DJ Direct-Drive and Vintage Gramophone.
- Adapts to the Fold 7: compact deck on the cover screen, full listening room when unfolded, and a tabletop layout when half-folded.
- Bit-perfect and Enhanced output modes, with an output panel showing the file format, the output device, the DAC's supported bit-perfect formats and an honest status lamp (green only when bit-perfect is confirmed).
- Lock screen, notification and headset controls; pauses when the DAC or earphones are unplugged.
- First-launch dust cover intro.

Known limits of this preview:

- Bit-perfect output covers 16-bit sources. 24-bit and 32-bit files currently play at 16-bit and the output panel says so.
- APE, WavPack, DSD and CUE sheets are not supported yet.
- No EQ, crossfade, playlists, lyrics or widgets yet.
- DAC hardware volume control is not wired yet. In bit-perfect mode, set the volume on the DAC and start low.

## Building

Push this folder to the `main` branch of a GitHub repository. The workflow in `.github/workflows/build.yml` builds a debug APK automatically; download it from the run's Artifacts section.

No signing keys or secrets are used. Each build is signed with a temporary debug key, so uninstall the previous build before installing a new one.
