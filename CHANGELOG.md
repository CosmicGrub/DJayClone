# Changelog

## [v0.20.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.20.0) - 2026-11-27

**Analysis speed and the whole-track waveform.**

- **The waveform covers the whole track** (up to 45 minutes), not just the first 3 minutes, so long tracks and mixes can be read and seeked end to end. Tempo, key and Auto Gain are still measured on the first 3 minutes and appear before a long waveform has finished drawing.
- **A track you have analysed before loads instantly.** The waveform, colouring, BPM, key and gain are saved per track (in the app's cache) and reused when the file's length still matches.
- **Much cheaper analysis.** The FFT now uses precomputed twiddle tables instead of computing about a million sines and cosines per transform, and key detection computes each bin's note once.
- **Less memory.** The decoder keeps only the first three minutes of audio in memory while the waveform is built as the audio streams past, and only one analysis runs at a time, so loading both decks together no longer doubles the peak.
- Oversized cover art is now really decoded down to the intended size.
- Verified on an Android 14 emulator with an 8-minute track: full waveform, BPM 120.1 on a 120 BPM file, cached result written.

## [v0.19.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.19.0) - 2026-11-07

**Set safety release: the app no longer ends a set, forgets it, or drifts under the OS.** Findings from the full audit (docs/app-audit.md), A1 to A10 plus the release-engineering work.

**One-time reinstall:** this release is signed with a real release key instead of the debug key, so Android will not update over an older install. Uninstall v0.18.x first (saved cues, loops and settings from the old install do not carry over), then install this APK. Future updates install normally.

- **Back no longer ends the set.** Back on the mixer sends the app to the background (decks keep playing, like any music app). It used to finish the Activity and release both players.
- **Decks keep playing in the background.** A media notification with a Pause-all button and headset/lock-screen button support appears while a deck plays, the CPU is kept awake, and the app is no longer a candidate for reclaiming mid-set. Swiping the app away from recents still ends playback.
- **The session comes back.** Tracks, positions, tempo, crossfader and sync lock are saved when you leave and every 20 seconds, and restored (paused) on the next launch, including after the system killed the app. Settings > "Restore decks when the app reopens" turns it off. Tracks that are no longer readable are skipped.
- **Audio focus behaves.** The app takes focus when a deck starts playing, not at launch (opening it no longer interrupts your music), asks again after a call or another app, and rotating no longer hands focus away.
- **Dialogs survive rotate, fold and DeX resize:** the "Load onto Deck?" confirm, the BPM sheet, the record rationale and the discard confirm. A second "Open with" while a load is waiting now says so instead of replacing it.
- **No lost edits:** pending cue, loop and BPM edits are written when the app goes to the background.
- **Locks are honoured by sync.** A locked deck can no longer be retempo'd by SYNC (the buttons dim, and sync waits until you unlock). The fold layout now has a lock control.
- **Fixes of my own mistakes:** "Forget saved cues and loops" now keeps your BPM corrections and its dialog says so; the library "last played" time is only recorded when a load really happens; turning Auto Gain on or off applies to the track already loaded.
- **Crash report.** If the app crashes, a short report is saved and offered (Copy / Dismiss) on the next launch.
- **Smaller and faster to start.** Release builds are now minified and resource-shrunk: the app is about 1.8 MB (was 13.8 MB) with 3 MB of code instead of 47 MB. Verified on an Android 14 emulator: launch, analysis (BPM and key), playback, the playback notification and media session, Back to background, and session restore.
- **Less background work.** The platter animation no longer recomposes every frame and does not run while paused, the recording clock updates once a second instead of per audio buffer, the level meters poll only while the app is on screen, and idle deck polling slows down.
- "Open with" no longer accepts file:// links; predictive back is enabled.
- Tests: 120 JVM tests (new: session codec, forgetting cues while keeping BPM).

## [v0.18.1](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.18.1) - 2026-11-07

**Audit release: defects found by a full read-through of the code (three independent reviewers plus Android lint), each checked against the source before fixing.**

Playback and analysis
- **Fixed: a slow analysis could land on the wrong track.** Loading a second track before the first finished analysing put the first track's waveform, BPM, key and auto-gain onto the new one (and could write a foreign BPM into the library cache). Analysis and cover-art loads are now cancelled on load and checked against the loaded track.
- **Fixed: Play did nothing after a track ran out.** It now restarts from the cue (or the start). Loading a track onto a finished or errored deck no longer starts it on the master output by itself; loop re-arming no longer restarts a finished deck.
- **Fixed: waveform did not line up on tracks longer than 3 minutes.** The waveform covers the first 3 minutes of analysis, but the playhead, cue, loop markers and tap-to-seek were scaled to the whole track. They now use the span the waveform really covers.
- **Fixed: analysis could run out of memory or hang.** The decoder boxed every sample (about 190 MB); it now uses a primitive buffer, always releases the codec, honours cancellation, handles output-format changes and gives up on a wedged decoder.
- **Fixed: echo could not be switched off while a track was analysing** (or when BPM detection failed). Echo now retargets when you correct the BPM.
- **Fixed: the level meter froze at its last value on pause/end.** `LevelAudioProcessor` no longer overrides `isActive()` incorrectly (an Android lint error that could report "active" after an output reset).
- Saved-state baseline: cues carried over from the previous track are no longer written as this track's record; a pad tapped before the track is ready still is.

Recording
- **Fixed: relaunching the app during a recording lost control of it** (idle REC button, no timer, take never offered for Save). The new session reattaches to a live or finished take.
- **Fixed: a disk or file error during a recording crashed the app or left a frozen timer.** Errors now stop the take visibly with what was saved. Setup failures release the recorder; a bad projection token no longer crashes.
- The system capture indicator ends when the take stops (not when you Save); audio dropped at the very end is written back as silence; status updates are race-free; Save survives any provider error and cleans up a half-written library row; a second unfinished take is offered after the first is saved or discarded.
- Missing-permission guard around the recorder (lint error).

App
- **Fixed: Library showed a spinner forever if storage permission was denied.**
- **Fixed: the keyboard shortcuts (Space, arrows) fired while typing in the library search** on a keyboard or DeX.
- **Fixed: the current screen was lost on fold, rotate or resize** (Settings/Library dropped you back on the Mixer; the cue-panel toggle reset).
- File handling: a provider that cannot persist a URI grant no longer aborts a batch import; removing an imported track frees its grant slot; "Open with" no longer queries the provider unguarded on the main thread.
- Embedded cover art is decoded at a bounded size (a 4000 px cover could use tens of MB or fail to draw).
- Settings read back from prefs/backup are validated and clamped; a bad value falls back to defaults instead of crashing at start.
- Library sort buttons scroll instead of clipping BPM/KEY; only one library refresh runs at a time.
- Settings switches are now one accessible control (label plus switch, 48 dp).
- The "Open with" intent filter is no longer BROWSABLE, so a web page cannot push a URI into the app, and is limited to content:// and file:// audio.

Not changed (noted for later): EQ/filter hard-clip with no headroom, phone-landscape layout, accessibility labels on the performance pads, locked decks can still become a sync follower.

## [v0.18.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.18.0) - 2026-10-17

**Quality-of-life wave 3: recording safety.** Recording had four ways to lose or corrupt a set; they are closed.

- **Records only this app.** Capture is now restricted to the app's own audio (both decks), so a video in split-screen, a message sound or another app's music can no longer end up in your mix. The on-screen note that said "only the mix audio is recorded" is now literally true.
- **A crash, kill or reboot no longer loses the take.** The WAV is written into app storage that is excluded from Auto Backup and cannot be cleared under pressure; its header is refreshed every ~2 s and the file synced every ~10 s, so it is playable at every moment and at most a few seconds are lost. On the next launch an unfinished take is offered back as "Recovered 1:42  SAVE  DISCARD". Verified on the tablet: force-killed mid-recording, relaunched, recovered. Takes under a second are cleaned up silently.
- **Storage guard.** The idle row says "Space for about 25h 12m", the live row shows time left (amber under 15 min, red under 3), and recording stops cleanly with your audio saved before the disk is full. Save checks free space first instead of failing halfway.
- **No dead timer.** The clock counts audio actually written. If capture stalls for 2 s the recording stops visibly ("Capture stopped unexpectedly - what was recorded is saved"). If the writer ever falls behind, the dropped span is written back as silence so the file keeps its real length, and a "glitch" note appears.
- **Stray-tap protection.** After 30 s of recording, STOP asks "TAP AGAIN TO STOP" (3 s window); DISCARD of a take 10 s or longer asks for confirmation.
- **Always visible.** A red REC strip with the running time shows over Library and Settings (tap to return to the mixer). The notification now reads "recording", ticks a live clock, has a Stop button, opens the app, and uses its own icon instead of a microphone.
- Sample rate follows the device output (44.1 or 48 kHz) instead of a hard-coded 44.1; recordings stop cleanly at the 4 GB WAV limit.
- Tests: 115 JVM tests (new: capture rate, storage maths, stop/discard guards, watchdog, notification text, WAV header build/parse/repair including unsigned sizes and the 4 GB clamp).

## [v0.17.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.17.0) - 2026-10-17

**Quality-of-life wave 2: tempo control, BPM rescue, lock and output safety.**

- **Tempo fader on every deck.** Drag for a tempo change (range selectable in Settings: 4, 6, 8, 10, 16, 25 or 50%), with a signed readout (`+3.25%`), a centre detent that returns bit-exact 1.0, double-tap to reset that deck, and an optional inverted direction. Engine updates are throttled while dragging. Moving a deck that is following a sync lock releases the lock instead of fighting your hand.
- **BPM correction.** Tap the BPM readout to open a dialog: halve, double, x1.5 or x2/3 (the fixes for the 3:2 and octave errors the analyser can make), a typed BPM, and a TAP pad. Works when detection failed and the deck shows `-- BPM`, which re-enables loops, echo, beat jump and sync for that track. The correction is saved per track (`b=` field in the track record), shows a pencil mark, can be restored to the analysed value, and updates the library BPM.
- **Tap tempo** tolerates a missed beat and fits tap times by least squares for a stable reading in a few taps.
- **Deck lock now really locks.** The keyboard shortcuts (Space, arrow nudges), the KEY toggle and the mix RESET button used to bypass a locked deck; they now respect it. RESET leaves locked decks' tempo alone and says so.
- **Pause when output disconnects.** Unplugging headphones or losing a Bluetooth/USB output pauses both decks instead of blasting the speaker (Settings toggle, on by default).
- Tests: 104 JVM tests (new: input gate, tempo fader maths, BPM maths, tap tempo, BPM record codec).

## [v0.16.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.16.0) - 2026-10-16

**Quality-of-life wave 1: performance controls, memory and safety nets** (djay Pro parity).

- **Saved cues and loops per track.** Cue point, loop and hot cues are remembered for each file and restored when you load it again (validated against the track's length, so a different file with the same name is never mis-applied). Settings has a "Forget saved cues & loops" button. Excluded from Auto Backup.
- **Loop/Jump pads.** New LOOP | JUMP tab on the pad panel: loop halve / double / move, and beat jumps of -4, -1, +1, +4 beats. Beat-loop chips light only when the active loop really is that length; tapping a lit chip turns the loop off.
- **Tap or drag the waveform to seek**; locked decks ignore it.
- **Time readout:** tap to toggle elapsed / remaining; pulses red in the last 30 s.
- **Crossfader curves** (Smooth, Linear, Sharp) and **reverse crossfader**, with labels that follow.
- **Safer loading:** optional confirmation before loading onto a playing deck, locked decks refuse loads, and playback errors now say what went wrong in plain language.
- **Undo for deleted hot cues** (5 s).
- **Keep screen on** while playing or recording (setting).
- Crossfader and sync state now live in an activity-scoped ViewModel, so they survive navigation to Settings.
- Fixes: seeking an ended deck no longer starts audio; a VIEW intent is not re-handled after rotation/fold; a beat loop clamped by the track end no longer claims a false beat length.
- Tests: 88 JVM tests (new: mixer maths, transport maths, track-state codec, guards).

## [v0.15.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.15.0) - 2026-09-28

Two more items from the same audit that produced v0.14.0.

- **Fixed: Auto Gain silently overwrote the GAIN fader.** Since v0.13.0, loading a loud track moved the GAIN slider itself to the auto-calculated level - visually indistinguishable from you having dragged it there. Auto Gain's attenuation is now a separate internal trim: the GAIN slider always shows exactly what you set it to, and the trim is applied underneath. Verified on a real tablet: after loading a loud test tone, the GAIN slider stayed at full while `dumpsys media.audio_flinger` showed the deck's actual playback volume at 0.279083 - exactly `gain(1.0) x trim(0.3947) x crossfaderFactor(0.7071)`.
- **Fixed: seeking on a VBR MP3 could land noticeably off-target** (cues, loops and hot cues are all seeks). By default Media3's MP3 extractor estimates a seek position from the bitrate of whatever it has already decoded, or from an encoder's approximate seek-table header when present - both coarse. The extractor now builds an exact seek index instead (`Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING`, confirmed by inspecting the library's own bytecode: this switches it from the approximate `XingSeeker`/estimation path to the exact `IndexSeeker` regardless of whether a Xing/VBRI header is present). Every other container Media3 handles was already exact.

Also found along the way: recording an already-loud deck showed the recorded level was undiminished by GAIN, the crossfader, or Auto Gain - confirming the audit's separate suspicion that the mix recorder captures pre-fader audio. Not fixed here; tracked as its own item.

## [v0.14.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.14.0) - 2026-09-28

**Audio-path correctness release.** Found by a code audit and confirmed on a real tablet by recording the app's own output and measuring it - before this release, moving FILTER to full low-pass left an 8 kHz tone at full level for ~9 s, and it collapsed (-65 dB) only when an unrelated tempo nudge happened to flush the audio chain.

- **FILTER, EQ and ECHO now take effect the instant you move them.** Media3 only re-checks whether an audio processor is active when the chain is flushed (a seek, cue jump, loop wrap, or tempo change), and these three reported themselves inactive while flat - so a knob move did nothing until something else flushed them. They now stay in the chain, keep their state warm, and are bit-exact when centred. Measured after: the same FILTER sweep silences 8 kHz within a fraction of a second, no flush needed; an EQ HIGH kill takes -23 dB off 8 kHz and leaves 200 Hz alone.
- **Fixed: ECHO switched off after being on could freeze the deck's audio.** The disabled echo returned without consuming its input, which spins the playback thread forever. Echo now ramps in over 5 ms and, when turned off, stops feeding new audio and lets its repeats ring out over about two taps before returning to a clean pass-through.
- **Echo no longer replays audio you never heard.** Media3 runs the audio chain up to 250-750 ms ahead of the playhead and throws that queued audio away on a seek, so an echo that kept its delay line across a loop wrap, hot-cue jump or scrub would play back the far side of the jump. Seeks now empty the delay line; a tempo nudge (which drains the chain into the live output first) keeps a ringing tail. Found by the pre-release review of this very change.
- **Hardened: a sink reset no longer zeroes the FILTER/EQ knob positions.** ExoPlayer resets the audio sink on stop/release and some stream changes (not on an ordinary track reload - a reload only flushes, measured on the tablet), and the processors used to forget the user's positions there while the deck UI kept showing them.
- **Fixed: tempo nudges and cue jumps no longer put a click into a filtered signal** - the filter/EQ state used to be zeroed on every flush.
- **Fixed: a fast flick of FILTER straight through centre no longer clicks.** The low-pass/high-pass tap swap used to happen at a buffer boundary while the filter was still fully in; it now fades to dry on the old side first.
- **Fixed: FILTER went silent on 22.05/24/32 kHz (and lower) sources** - its fixed 20 kHz open end is above Nyquist there. Cutoffs are now clamped below Nyquist.
- **Changed sound: the EQ shelf slope is now what the code always claimed it was** (RBJ S=1). LOW/HIGH kills reach their full -26 dB (60 Hz was -22.7 dB) and no longer leak about -3.5 dB into the mids. Expect kills to sound a little deeper and more decisive.
- **Fixed: echo and beat loops applied the playback speed twice.** They are sized from the track's analysed BPM in source time (echo sits before the speed stage; loop points are source positions), so a 1/2-beat echo or a 1-beat loop at 88% speed is now a true beat instead of 12% off.
- **Fixed: ECHO on a fresh deck ran a 1-sample comb filter** until a division chip was tapped; the delay is now seeded from the track's tempo when echo is armed.
- Tests: 25 new JVM pipeline tests drive the real processors through Media3's real audio pipeline (`FxPipelineTest`, `PipelineRig`), including a replay of `DefaultAudioSink`'s drive loop with a stall guard, seek-versus-tempo flush semantics, RBJ reference curves, neutrality, click guards and the time-base invariant through the real speed stage. Each guard was checked by mutation: re-introducing the old behaviour makes the intended test fail.
- Known limitation, not addressed here: the filter's knob is smoothed once per audio buffer, so a single instantaneous full-range jump steps the cutoff by octaves at once (a tone near the cutoff can click). Per-sample coefficient smoothing is a separate improvement. README corrected: `AudioAnalyzer` and `TempoSyncMath` are not yet unit-tested.

## [v0.13.1](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.13.1) - 2026-09-12

- The track library no longer surfaces voice memos / call recordings (e.g. Samsung Voice Recorder's "Recordings" folder) alongside real music. MediaStore's audio collection doesn't distinguish speech from music on its own, so anything in a recognized voice-recorder-style folder is now filtered out of the scan. Found during an end-to-end integration pass, where a personal voice recording showed up as an ordinary-looking library row.

## [v0.13.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.13.0) - 2026-09-12

- **Auto Gain** — on track load, analyzes the track's overall loudness (RMS) and normalizes the deck's GAIN toward a -12 dBFS ceiling. Attenuation-only by design (Android's `Player.volume` API is hard-capped at 1.0, so there's no way to boost past unity anyway) - a track already quieter than the ceiling is left untouched rather than clamped/boosted, which would risk clipping transients that were never near 0dBFS. On by default; toggle in Settings. The measured value is always cached alongside BPM/Key regardless of the setting; only *applying* it to the deck's gain is gated by the toggle.
- Verified on real hardware: a real music track measured well below the ceiling correctly triggered no change (cross-checked against an independent ffmpeg-decode + Python RMS/dBFS recomputation of the same source file), and a synthetic loud test tone with a known expected gain (~0.395) correctly triggered visible attenuation, confirmed both visually and via pixel-level measurement of the GAIN slider's fill.

## [v0.12.3](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.12.3) - 2026-09-12

- Fixed a second live-mix recording in the same app session silently never recording anything (a stale `Job` reference blocked capture from restarting) - found while gathering audio evidence for Key Lock's pitch-preservation behavior.

## [v0.12.2](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.12.2) - 2026-09-12

- Fixed TableTop's RECORD and CROSSFADER controls being completely unreachable (no scroll mechanism on the center column) - found on the first real physical-fold test of a Z Fold 5.

## [v0.12.1](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.12.1) - 2026-09-01

- Library search now matches a track's detected Camelot key (exact match, e.g. `8B`) alongside title/artist.
- Added this CHANGELOG, a README, and `.gitattributes` to the repo.

## [v0.12.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.12.0) - 2026-09-01

- **TableTop arrangement** (Stage 10c) — a posture-aware layout for a foldable opened to a horizontal-hinge "laptop" angle and set on a table. Splits at the real hinge position (live sensor data, not a guessed midpoint): a "glance" zone above (both decks' track name/waveform/BPM/key) and a "touch" zone below (transport, EQ, filter, cue/loop/hot cues, nudge, sync, crossfader, recording). Overrides the normal width-based arrangement choice whenever the device reports this posture.
- Debounced the underlying fold-angle signal so mid-fold gestures don't flicker the whole UI.
- Not yet verified against a real physical fold.

## [v0.11.0](https://github.com/CosmicGrub/DJayClone/releases/tag/v0.11.0) - 2026-09-01

- **Key Detection** — analyzes each track's harmonic key (Krumhansl-Schmuckler profile matching over a chromagram) and displays it in Camelot notation (e.g. `8B`, `5A`). Shown on both decks and in the library's KEY column, sortable by real Camelot wheel position. Backed by real unit tests, including synthetic-chord-tone tests through the full FFT → chromagram → correlation pipeline.
- **Key Lock** ("Master Tempo") — keeps a track's pitch locked to its original value while tempo-sync or nudge changes its speed, using Media3's built-in pitch-independent time-stretching.
- **Tempo-Sync v1** — ratio-aware beat-sync recognizing half-time/double-time relationships (e.g. 140 BPM vs. 70 BPM) instead of only forcing 1:1 matches, with an AUTO/1×/2×/½× override and an exposed tolerance setting.
- 3-band EQ, spectral-colored waveform, VU-style level metering.

## v0.7.0 - 2026-08-25

Initial public release. Playback and dual-deck mixing, BPM sync, cue/loop/hot-cues, live-mix recording and export, filter/echo FX, adjustable settings, a MediaStore-backed track library, and adaptive tablet/foldable layout (Compact/Medium/Expanded).
