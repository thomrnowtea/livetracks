# Changelog

All notable changes will be documented here. Versions follow Semantic Versioning while LiveTracks remains pre-1.0.

## Unreleased

## [0.2.0-alpha.9] - 2026-08-23

### Added

- Added a non-destructive Compose instrumentation suite and CLI runner that update test APKs in place, exercise both orientations and core navigation, and restore the library and preferences even after failure.
- Added deterministic emulator smoke coverage for configured playback and continuous transition into the next playlist cue.
- Added a protected startup state that does not expose a partially loaded or corrupt project library to the editor.

### Changed

- Store fully predecoded native sources as PCM16 and enforce an aggregate source-data budget of 192 MiB for 32-bit processes and 384 MiB for 64-bit processes. Long-show streaming remains pending.
- Upgraded project persistence to checksum-protected schema v7 with bounded decoding, atomic replacement, backup recovery, and interrupted-write recovery.
- Hardened update discovery to evaluate every eligible release, skip invalid entries individually, and select the greatest valid Android version code independently of GitHub API ordering.
- Hardened APK installation checks around exact metadata identity, archive size, strictly newer version codes, and Android signing-certificate lineage.
- Changed continuous-playback emulator smoke coverage from an early fixed wait to bounded polling until the second cue is selected and its transport advances, with crash checks throughout the wait.
- Improved accessibility semantics and minimum touch targets across primary navigation, timeline controls, mixer faders, rotary controls, Settings, and Stage Mode.

### Fixed

- Prevented cancelled or stale audio preparation jobs from publishing JNI state or metadata after Stop, Panic, selection changes, or a newer load generation.
- Restored safe media audio focus and reversible Do Not Disturb behavior in Exclusive Performance Mode, including interrupted-session recovery and OEM media-mute handling.
- Bounded Android decoder artifacts with content fingerprints, cancellation cleanup, timeouts, and LRU eviction instead of allowing stale decoded files to accumulate indefinitely.
- Serialized and atomically published voice-cue rendering so cancelled or obsolete TTS output cannot replace the active cue set.
- Made hardware callbacks idempotent and kept route changes behind explicit output revalidation.
- Preserved valid non-persistable audio imports while releasing only orphaned persisted SAF grants.
- Hardened waveform parsing and cache validation against malformed, stale, non-finite, or checksum-invalid data.

### Safety

- Documented that three-ABI packaging and emulator verification do not certify physical routing, latency, long-session stability, or OEM-specific Exclusive Performance Mode behavior.
- Added a repeatable private-device validation checklist for install/update, real audio, routing, Exclusive Performance Mode, timeline editing, and soak testing.

## [0.2.0-alpha.8] - 2026-08-13

### Added

- Added per-song TAP tempo based on the interval between consecutive presses, with exact domain tests for valid and rejected intervals.

### Changed

- Reduced primary navigation to four equal full-cell destinations in both orientations: Projects, Playlist, Stems, and Settings.
- Moved the per-song Metronome beside Timeline and Mixer inside Stems, with Metronome positioned first for immediate access.
- Simplified every song to one editable metronome configuration seeded from the project default; removed the Template/Inherits/Custom selector and its duplicate heading.
- Moved Native Click, MAIN Audition, Single Mix/Stereo Split, and current hardware routing into the new **Settings → Metronome** section between General and Stems.
- Refreshed the English and Spanish project documentation and the five current product screenshots.

## [0.2.0-alpha.5] - 2026-08-13

### Added

- Added contextual project and playlist mixers using the same adaptive console language as stem mixing: vertical channel strips with horizontal scrolling in portrait, and full-width horizontal channels stacked vertically in landscape.
- Added editable-playlist double tap to open a song Timeline, Stage Mode double tap to play immediately, and automatic play-through to the next playlist item after natural completion.
- Added a versioned persistent waveform cache validated against source size and modification time. Cached envelopes for every project are preloaded before the first UI state, avoiding repeated analysis on normal relaunches.

### Changed

- Replaced the global Master workspace with a unified Click and Routing workspace; project, playlist-item, and stem mixing now live beside the corresponding list or Timeline instead of behind a second hierarchy.
- Bus channels are selected by touching the strip itself and use a colored border for feedback, removing the ambiguous action icon beside PAN.
- Reworked the collapsed portrait transport around a dominant Play control and a separate full-width progress row.

### Fixed

- Continuous show playback no longer pauses after advancing to the next playlist item.
- Exclusive Performance Mode now requests normal media audio focus while Do Not Disturb handles interruptions, avoiding OEM treatment of the app as a transient call/alarm source.

## [0.2.0-alpha.4] - 2026-08-13

### Fixed

- Portrait mixer faders now claim only vertical drags, allowing horizontal channel scrolling even when the gesture starts over the fader surface.
- Mixer strips now use accessible neutral surfaces while preserving each stem's exact Timeline color on the channel guide, meter, fader, pan control, and gain readout.
- Landscape now stacks full-width console channels vertically; every row places meter, horizontal fader, pan, Mute, and Solo on one operational line, while portrait retains vertical strips.
- Restored rectangular console fader caps and made Mixer/Master icons rotate with orientation so their visual direction matches the active layout.
- Added a persistent 60 dp compact transport that keeps Previous, Play/Pause, Next, progress, time, and overflow visible while moving Stop into overflow; the expanded editor transport remains one tap away.
- Extended the restrained transition system to global workspace changes and Timeline/Mix Console switching instead of limiting it to Master and a few collapsible panels.

## [0.2.0-alpha.3] - 2026-08-13

### Added

- Added a persistent Timeline Snap switch: enabled drags land exactly on the visible 250/100/50/10 ms zoom unit; disabled drags remain frame-accurate and free.
- Added a dedicated SVG Snap control and an explicit `FREE`/`LIBRE` scale state.

### Changed

- Reworked stem dragging around a continuous local preview with one persisted edit on release, avoiding the previous stepped, write-heavy gesture.
- Kept zoom-out, zoom-in, and the current scale permanently visible in the Timeline toolbar in portrait and landscape.
- Rebuilt click/tempo editing with project/custom source cards, a compact console-style clock module, directly writable decimal BPM and meter values, safer click routing groups, and independent adaptive scrolling.
- Removed fixed meter presets and duplicate tempo/meter readouts. Numerator and denominator now accept any value from 1 through 32, while BPM accepts 20 through 400 without rounding away decimals.
- Removed the redundant Master title bar in both orientations. Landscape now separates global navigation on the left from a Master-only rail on the right; portrait uses an icon strip and a single Template/Inherits/Custom source selector. The scrollable console keeps tempo and meter side by side in landscape, stacks them at full width in portrait, and places full-size click output and MAIN audition below. Landscape show-output modules now scroll independently when needed, without forced height or wasted space.
- Turned Master section navigation into four equal full-cell targets in both orientations, unified project/song output panels around one console component, moved the song Mix action into its summary header, and made routing content scroll reliably on short screens.
- Added short restrained transitions to collapsible Timeline, Playlist, Master, and Settings surfaces and corrected cramped portrait/landscape dialogs.
- Gave debug builds a separate application id and label so emulator QA can coexist with a signed LiveTracks release installation.

## [0.2.0-alpha.2] - 2026-08-13

### Added

- Added `armeabi-v7a` packaging for 32-bit ARM devices alongside the existing `arm64-v8a` and `x86_64` targets.
- Added cross-platform Gradle gates that reject debug or release APKs missing the native engine, Oboe, or shared C++ runtime for any supported ABI.

### Safety

- Added compile-time lock-free assertions for the 64-bit transport and metronome atomics used by the realtime callback.
- Documented that ABI packaging does not replace physical playback, latency, routing, or low-memory validation on 32-bit hardware.

### Changed

- Updated CI and release actions to their current Node 24-compatible major versions, with automated patch updates and manual coordinated minor/major upgrades for the Android/Kotlin/native-audio toolchain.
- Made English the default repository README and preserved the complete Spanish documentation in `README.es.md` with bidirectional language navigation.

## [0.2.0-alpha.1] - 2026-08-13

### Added

- Musical beat/downbeat grid and beat-aware clip snapping for every master timeline.
- Typed, draggable section markers with optional pre-rendered voice cues and configurable lead beats.
- Clip extraction into a new independent master track with its own metronome and full Undo/Redo support.
- General Settings switches for keep-screen-awake and exclusive performance mode using audio focus and temporary Do Not Disturb access.
- Safe SVG previous/next transport controls that stop and arm the neighboring playlist item without autoplay.
- Full-screen Stage Mode for drummer-operated playback with a clean cue list, armed/live feedback, next-song preview, and extra-large Previous/Play/Stop/Next controls.
- Per-song tempo-grid visibility and a persistent, single click-reference stem that replaces the native click while remaining MONITOR-only.

### Changed

- Expanded the native source bank to reserve 32 solo-safe, MONITOR-only voice-cue slots after the 16 user stems.
- Removed the duplicate project creation action from the empty Projects state.
- Moved Timeline/Mix Console selection into the global context header and removed the redundant track header row.
- Kept the Timeline tool rail and stem-label panel independently collapsible, with the chevron anchored consistently on the right.
- Replaced the endless waveform-analysis placeholder with explicit empty-region and unavailable-waveform terminal states.
- Replaced text actions such as GO, Rename, Open, and Master with original SVG controls and accessible descriptions.
- Rebuilt the Timeline toolbar as four persistent editing actions plus a contextual overflow, eliminating horizontal button scrolling and inline zoom-scale text.
- Rebuilt transport around a large circular Play control, a full-width progress row, and a secondary action menu.
- Reorganized Master into show output, song output, click/tempo, and routing scopes with icon navigation and adaptive summaries.
- Increased the global minimum font scale, removed labels from persistent navigation rails, reduced decorative button chrome, and standardized margins on an 8/4 dp grid.
- Made the Playlist preparation header collapsible and moved rename, Master, and delete into its overflow so Stage Mode and Add remain primary.
- Clarified the musical grid hierarchy: amber downbeats, high-contrast beat lines, subdued time subdivisions, and a separate amber playhead.
- Rebuilt the marker editor with adaptive section chips and a compact voice-cue control.
- Audited the live Español/English switch, including persisted language selection and previously untranslated transport/Master states.
- Rebuilt the public repository landing page with real app screenshots, a concise product hierarchy, installation and safety guidance, navigable technical documentation, and responsible disclosure instructions.

### Safety

- Voice synthesis and validation occur only while editing; no TTS, file access, allocation, or JNI was added to the realtime callback.
- Exclusive mode restores the previous interruption policy on Pause, Stop, Panic, route invalidation, and normal controller shutdown.
- A click-reference stem is converted to CLICK, forced to negative-infinity MAIN send, and disables the native click generator until the reference is removed.

## [0.1.0-alpha.1] - 2026-08-11

### Added

- Adaptive Projects, Playlist, Timeline, Mix Console, Master, and Settings workspaces.
- Persistent Spanish/English preference, general settings, stem import defaults, and About credits.
- Original LiveTracks fader/waveform brand mark and DAW-oriented typography/color system.
- GitHub CI and tag-driven, consistently signed APK releases with SHA-256 checksums and stable download metadata.
- Real WAV waveform envelopes, millisecond Timeline zoom, a draggable global playhead, clip snapping, and non-destructive stem splitting.
- Original SVG icon source sheet and Android vector exports for navigation, editing, transport, and mixer controls.
- In-app release updater with stable/pre-release channels, resumable downloads, SHA-256/package/signature checks, and explicit Android installation approval.

### Changed

- Increased the application font scale and reduced permanent Timeline actions by moving clip tools into the selection context.
- Expanded the README with the complete project hierarchy, show workflow, audio architecture, safety model, supported formats, and current limits.
- Enlarged iconography and touch targets, and removed duplicated brand and Settings controls from the wide layout.
- Clarified that release-signing material and recovery instructions remain outside the public repository.

### Safety

- Click and cue MAIN sends remain muted by default.
- Physical route changes stop output and require revalidation.
