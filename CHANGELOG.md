# Changelog

## [2.18.1] - 2027-01-02

### Fixed
- Navigation touches no longer randomly die: folded compact circles are only composed while folded (invisible alpha-0 circles were still hit-tested over the resting tabs), and the pill uses one proven gesture detector (slop + vertical rejection + velocity settle) instead of competing overlay handlers that consumed tap/drag events.
- Discord presence now self-heals: a periodic heartbeat re-asserts the activity and reconnects re-send it immediately, fixing cases where the presence silently disappeared while the connection stayed alive.

### Changed
- Folded mini-player is now a true Mornye-style compact bar (smaller art/buttons, seekbar hidden, no layer scaling), and its forward button was removed — skip tracks by swiping or from the queue.
- Adapted background is superfast and live: 220ms palette glide, 180ms ambient crossfade, palette prewarmed at playback start so opening the player recolors instantly.

## [2.18.0] - 2027-01-02

### Changed
- Navigation bar rebuilt from scratch as a faithful Mornye port: folding liquid-glass capsule (selected destination morphs into compact leading/search circles), selection lens with held swell, drag-under-finger preview with release-velocity carry, Search as the last capsule destination.
- Rendering fully optimized around it: settle-only backdrop captures, single-draw frost/tint/rim, fold geometry read in layout/draw phases (zero recomposition while collapsing), quantized mask colors, gesture detectors that never starve item taps.
- Adapted background is superfast: 220ms palette glide, 180ms ambient crossfade, smaller palette samples, and the mini-player prewarms the playing track’s palette so opening the player recolors instantly.
- Mini-player truly shrinks (uniform scale, no text/artwork congestion) on the folded circles’ baseline, and long song titles/artists slide smoothly in a seamless marquee only when they don’t fit (paused while playback is paused).

## [2.17.17] - 2027-01-02

### Changed
- Navigation bar rebuilt from scratch as a faithful port of Mornye's bottom bar: glass capsule with the iOS 27 liquid-glass material parameters, selection pill with held-lens swell, drag-under-finger preview with release-velocity carry, Search as the last capsule destination, and a fold where the capsule morphs into compact leading/search circles while the foreground fades.
- Nav rendering is optimized: backdrop captures only fire on settle (no mid-scroll PixelCopy churn), the frost/tint/rim draws are single-pass, and all fold geometry reads in layout/draw phases so collapsing costs no recomposition.
- Mini-player now truly shrinks when the chrome folds — a uniform scale of the whole bar (text and artwork shrink proportionally instead of being squeezed by a narrower layout), clearing the folded side circles.
- Long song titles and artist names in the mini-player slide smoothly in a seamless marquee (pause, constant-speed travel, wrap) only when they don’t fit; short names stay static.

## [2.17.16] - 2027-01-02

### Changed
- Navigation bar is back to the clean Material design: search is a detached orb button again (not a dock tab), icons are filled-when-selected / outlined-when-not in theme colors, and the selection indicator is a plain tonal pill — the magnifying/oval lens experiment is removed.
- Nav backdrop capture optimized: refreshes now only produce the blurred frost the dock actually draws (the unused sharp magnification capture was removed), roughly halving per-capture cost.

### Fixed
- Mini-player shrink animation no longer glitches: dock-collapse shrinking now scales in the draw phase instead of re-measuring the whole bar's layout every animation frame.

## [2.17.15] - 2027-01-02

### Changed
- Navigation bar fully replicated from the Mornye reference recording: search is now the fifth dock segment (the selection lens travels onto it while search is active, and dragging to the far right opens search), all glyphs are filled (white unselected), and the selected item uses your theme's primary color for its icon and label.
- Selection lens is a true oval matching the reference: ~1.5 slots wide at rest, slightly taller than the dock, with barrel-distortion magnification (center bulges most) and chromatic rim fringe over a live frosted backdrop.
- Nav backdrop now refreshes during any scrolling (page swipes and in-page list scrolls in Library/Discover and everywhere else), so the glass stays live instead of freezing over content.

### Fixed
- Trending This Week list no longer freezes on the same top entries for weeks: chart sources are now interleaved round-robin (daily iTunes RSS leads, then YouTube, then streaming charts) so fresh entries reach the visible top instead of sitting below a capped feed.

## [2.17.14] - 2027-01-01

### Added
- YouTube superfast start: a direct Innertube player request (ANDROID_VR client, verified unthrottled audio URLs) now resolves single-video streams ahead of the yt-dlp cascade, with full yt-dlp fallback on any failure.
- YouTube search gets the same direct Innertube fast path (compact video rows) ahead of the yt-dlp search scrape.

### Changed
- Lyrics discovery tiers now run concurrently instead of sequentially, and the winner commits early (slow tier-3 fallbacks are cancelled after a short cap once a result exists; the source picker backfills missing providers on demand). Typical time-to-lyrics drops from ~8–12s to ~2–3.5s.
- Adapted player background now glides smoothly on song change: one 850ms color tween for the whole gradient and a two-layer 450ms cover crossfade, replacing instant image swaps and a unanimated gradient seam.

## [2.17.13] - 2027-01-01

### Added
- Lyrics source picker rebuilt Mornye-style: frozen snapshot, pre-allocated rows for every provider, on-demand fetching for unanswered providers, animated row growth, dimmed not-found rows, settle-then-close picks, and confirm-before-replacing saved lyrics. New providers AMLL TTML DB and LRCMux (from the Lyrics Hub extension lineup) join the cascade.
- Play-while-downloading: tapping download on a single song starts streaming playback from the beginning immediately while the file downloads in the background (batch downloads stay silent).
- Amazon Music links now resolve via crawler-prerendered page titles (track-aware via trackAsin, embed fallback), verified against live Amazon album/track pages.

### Changed
- Lyrics presentation is full-area like the reference video: the fetch/offset/source bars moved into the picker (Tools section) behind a small floating tonal button, type increased to 26sp with distance defocus blur and deeper fade.
- Auto-scroll lag removed: the continuous drift collector (constant layout passes) is gone; the list springs to the focal line only at line changes, so idle playback costs zero layout work.
- Player animations are never skipped: springs everywhere (artwork breath/zoom, swipe settle, chrome fold, stage morph, lyric rows) — and album art now gently shrinks to 0.92x while paused/stopped.
- Equalizer overhaul (Poweramp/Mornye-style): vertical band faders wired into Settings and the DSP sheet (10/15/25/31 bands), a visible EQ Master switch with honest bypass state, and generous curve-drag capture.

### Fixed
- Player free-placement drag froze/jumped after the first drag (stale state capture after persist).
- Tag editor sheet: bleed-through from the player behind it, clipped/wrapping action buttons, and the lyrics field opening scrolled to the end — now opaque, single-line actions, taller field opening at the LRC start.
- GitHub releases now publish real changelog notes (sections backfilled for 2.17.0–2.17.12).

## [2.17.12] - 2026-12-31

### Fixed
- Analytics now registers listening reliably: the playback tracker feeds Room history/completions and Rewind events from the canonical play-count gate (starts on every play instance, completions at >=90% heard), covering dual-deck, repeat-one and other callback-bypassing paths; the summary merge counts completions plus non-skipped starts instead of discarding started-but-skipped songs.

### Changed
- Lyrics smoothness/performance pass: removed the per-line progress bar, distant lines snap instead of spring-animating, continuous-scroll drift ticks are throttled, and scroll/settle springs are softer for a slower glide.

## [2.17.11] - 2026-12-31

### Added
- Lyrics discovery now collects results from every provider tier (bounded deadlines) for the source picker, including usable-but-unverified results tagged "Unverified" with previews; every answering provider appears in the picker while the fastest verified result remains the default.
- Unified lyrics button: one always-visible button opens a sheet with the provider source list (language, synced badge, opening-line previews) plus Type toggles for Romanized, Translation, and word-by-word highlight.

### Changed
- Lyrics area normalized to a plain readable presentation (20sp/28sp, uniform line heights, no glow/pill effects) with Apple Music-style continuous highlighting: sung lines fade dimmer than upcoming lines, the word sweep wipes continuously without bounce, and the list drifts slowly and continuously as playback advances through the current line.

## [2.17.10] - 2026-12-31

### Added
- Mornye83 built-in lyrics providers ported: LyricsPlus (KPOE), lrc.red (Apple TTML by ISRC), LyricsHub (synced LRC catalog), and keyless Genius lyrics scraping; Paxsenix Apple gained the Zarz-LRC fallback endpoint. Spotify/Deezer-via-Paxsenix were not ported because those upstream routes now return 403.
- Lyrics language/provider alternates: discovery keeps every verified result (winner first) with language detected from the lyrics text, selectable from a source sheet with per-provider previews.
- KuGou lyrics switched to the verified pc flow (lyrics.kugou.com) after the legacy krcs host returned empty candidates.

### Changed
- Home/Discover section header rhythm unified (20dp top / 8dp bottom) for a consistent premium feel.
- Bounded memoization on hot normalization paths (normalizeText/splitArtists choke points, prepared track features) cutting repeated bundle-regen and match-scoring work.

### Fixed
- Blank band above the mini-player when the nav dock collapses: page bottom insets now follow dock-collapse progress in the layout phase.
- Selection actions dock sits just above the mini-player (removed double inset); fast-scroller clearances and list-end spacers trimmed accordingly.

## [2.17.9] - 2026-12-28

### Changed
- Lyrics payload removed from library list flows (Room projection + single-column fetch by id) with write guards so batch jobs can never wipe saved lyrics; full-row paging retained for scanner/enricher/backup paths.
- YouTube cross-provider fallback uses a bounded query ladder (ISRC, artist+title, core title, title-only) instead of a single fragile query.
- Nav backdrop captures refresh faster during pager flights (100ms scrolling / 300ms idle polls, throttled mid-scroll captures).
- Programmatic scrolls use tuned app springs; main-thread IO removed from diagnostics/MilkDrop init paths.

### Fixed
- Discord artwork: plain http art is upgraded to https instead of dropped, over-long upgraded URLs fall back to the original.
- Selection actions and search chips alignment; Library page gained the bottom clearance other pages already had.

## [2.17.8] - 2026-12-27

### Fixed
- Lossless playback: probes now await in preference order and return at the first reachable candidate; phase timeouts no longer invalidate unproven URLs, and lossless is preferred unless the 320 tier is selected.
- Landscape lyrics area enlarged with scaled text and no layout shift when synced lines appear/disappear.
- Visualizer tap feeds a full contiguous 1024-frame window (was sparse tail snippets), fixing smeared/laggy response.
- DSP: resampling-rate choice now persists; reverse-sync persistence debounced and no-op syncs skipped.

### Changed
- Downloaded-track lookups derive from the shared index and cache the fallback index by list identity.
- Premium artwork rims completed on YouTube playlist and Home/mini-player peek thumbnails.

## [2.17.7] - 2026-12-26

### Added
- Native Tidal/Qobuz/Amazon/Gaana link resolution in the existing resolver (page-meta title/artist extraction); the Odesli layer was removed after its public API was retired (401).

### Changed
- Because-You-Listen shelves blend internet tracks (locals capped ~60% when online candidates exist); lossless stream candidates are probed first with a larger phase budget.
- Nav lens pill stays normal-sized during pager scrolls; player customization reached landscape parity and is tagged WORK IN PROGRESS in Settings.
- Networking: JioSaavn fallback endpoints race concurrently after the first yields nothing; per-artist normalized names cached in track features.

### Fixed
- Premium neutral rims unified on artwork placeholders, search rows, Home cards, and mini-player peeks.

## [2.17.6] - 2026-12-26

### Added
- Random playstyle: one-tap full-internet shuffle (broad random queries merged across catalog + YouTube) from the Discover header.

### Changed
- Premium Discover unification (cards, titles, rhythm, white play buttons); most Home discovery content moved to the Discover tab.
- Recommendations regularly blend latest/trending internet tracks (freshness-gated pool, chart front-loading, 12-minute pool TTL); taste-profile stage split from bundle scoring so pool/track churn no longer rebuilds it.

### Fixed
- Discover shelf overlap from multi-row slots stacking in the lazy list.
- Library top bar now scrolls/collapses with the list and locks open while interacting; animation teleports in nav morph and header lock removed.
- Nav backdrop capture uses the exact rect beneath the bar (no shifted-strip artifacts).

## [2.17.5] - 2026-12-25

### Added
- Optional self-hosted yt-relay (extraction/search only, token auth, bounded cache) with local yt-dlp fallback always available.

### Changed
- Progressive search: catalog results stream in as soon as they land instead of waiting for the slowest branch.
- Stream candidates probed concurrently in preference order; temp-cache lookups probe by filename first; YouTube stream entries live 3h (expiry validated per hit).

### Fixed
- Liquid-glass nav rebuilt to the reference optics (near-transparent capsule, magnifying lens, roaming specular).

## [2.17.4] - 2026-12-25

### Changed
- Liquid glass engages for existing installs (one-time migration) with full glass optics across nav dock, lens, orb, mini-player, menus and overlays.
- Customization sliders de-lagged (persist on release, quantized placement drags); no-op speed/pitch updates skipped.

### Fixed
- Discover item placement animates on data updates; glass slider state delegate import.

## [2.17.3] - 2026-12-25

### Added
- Instant online queueing (zero-network enqueue with background stream upgrade) and synced tab sliding (lens follows pager flights).

### Changed
- Liquid-glass behaviors: velocity lens stretch, roaming specular highlight, dock settle pop, orb press physics; backdrop capture gated to started lifecycle and pooled/Adaptive.

### Fixed
- Control remapping gesture ownership and keyed reorder rows; DSP global-state restore deferred off the main thread; hero artwork pager easing.

## [2.17.2] - 2026-12-25

### Changed
- Progress smoothness: widget updates throttled to 500ms with projection, mini-player extrapolation with glide-on-resume instead of snap-twice.
- Discover split into per-slot items for smoother scrolling; filtered queue rows animate.

### Fixed
- Nav drag stall and edge-zoom wiring; dead chart state removed from Home.

## [2.17.1] - 2026-12-25

### Added
- Discover tab (Library/Queue preserved) with Home discovery content moved over; artist-search shortcut in Library presets the Artists search filter.
- Free player placement: drag any control anywhere in edit mode (persisted offsets).
- True backdrop blur for the nav dock via PixelCopy capture (exact-rect, settle-triggered).

### Changed
- Nav bar rebuilt as a Liquid Glass capsule from the reference recording, with delta-based lens drag and glitch-proof animations.
- Back press closes the full player before background places (search overlay, pager, settings).

### Fixed
- Discover move compile errors and nav drag/edge-zoom glitches.

## [2.17.0] - 2026-12-25

### Added
- Liquid Glass system end-to-end (toggle + intensity, default on): nav dock/lens/orb, mini-player, player menu, settings cards, search overlay.
- Player control customization: visibility, capsule/metadata order, five size scales, bottom-chrome order, free-placement offsets (persisted).
- Studio Default clean-chain DSP preset; full DSP engine state persists globally across restarts.
- Studio Chain truth layer: live active-section flags from the compiled snapshot through the processor to the UI chain strip.

### Changed
- Navigation bar becomes iOS ultra-thin material with zero theme tint.

### Fixed
- Lyric ticker reserves exact visible height when no timestamped lines exist (no artwork shift); customization sizes-batch compile errors.
## [2.16.0] - 2026-12-24

### Added
- Daily Mix cards open an inspect sheet (browse tracks with artwork, Play All, or tap a track to start there); the play badge still plays instantly.
- Settings equalizer rebuilt: draggable live frequency-response curve, 10/15/25/31-band selector, preamp slider, and the parametric section embedded in the page; the DSP sheet gained the same draggable curve.
- Settings DSP state now persists across restarts and stays in sync with the DSP engine/sheet (no more stale sliders after changes elsewhere).

### Changed
- Player ⋮ menu restored to the dark-glass Mornye popover (narrower, width-capped); queue upcoming list uncapped so explicit queues show in full.
- Playback honors the saved audio-quality setting (previously ignored by all playback callers) and probes lossless candidates first unless the 320 tier is selected, with phased fallback so unavailable lossless never blocks normal playback.
- Settings hub decluttered: hero console and quick-tile bento removed (their toggles live in their sections); hero pills deliver long-press on release so hold-to-configure (AudioMix, shuffle) actually opens.

### Fixed
- Release workflow pinned the wrong action SHA for artifact download (upload-artifact's commit); corrected to the real download-artifact v4.3.0.
- EQ curve drags no longer hijack page scroll unless they start on a curve point.

## [2.14.0] - 2026-12-23

### Added
- YouTube album browsing from Home (Albums toggle on the YouTube shelf; albums open in the existing playlist browser without touching playback).
- Manually queued songs are marked `QUEUED` and tinted like Play Next, and the marker survives restarts; queue moves clamp to the entry's own section instead of being silently rejected.
- Shareable Wrapped recap as a PNG card in addition to text, captured with Compose graphics layers and shared through the FileProvider without interrupting playback.

### Changed
- Premium UI pass across every non-player surface: one radius family, one glass fill, one hairline weight, a coherent type scale with tabular figures, unified empty/loading states, consistent press feedback, ellipsis and touch-target fixes.
- Launch theme paints the app canvas so cold start and the system splash never flash the stock Material shade.
- Networking: album stream resolutions run bounded-parallel with ordered enqueue, and concurrent resolutions of the same item share one in-flight result.
- Fullscreen lyrics: reading direction now comes from the lyrics list's visible window, so scrolling down actually hides the player chrome and scrolling up restores it; karaoke auto-scroll never toggles it.

### Fixed
- Playback: autoplay exclusions honoured by skip/fill, completion callback before advancing, gapless preview keyed by entry id, shuffle-off adopts the shuffled order (no resurrected cleared tracks), restore applies repeat and autoplay mode and never plays the wrong track, STOP_PLAYBACK respected by upcoming, redundant library revision bumps avoided.
- PartyLink beacons no longer broadcast the token or PIN; guests only play after authorizing with the entered PIN, and `/authorize` is throttled per IP.
- NAS/server credentials AES-GCM encrypted with legacy migration; stream URLs are credential-free refs minted fresh at play time; offline pin streams to a temp file and renames atomically.
- Downloads: startup sweep for orphaned `.part`/zero-byte/`IS_PENDING` rows, atomic temp publish, filename reservation retry, yt-dlp size cap and URL scheme validation.
- Crash logs redact credentials before persisting; playlist and library imports are size-bounded.
- YouTube trending refreshes after a restart inside the freshness window, chart waiters survive owner cancellation, and playlist search uses a supported results URL.

## [2.13.9] - 2026-12-23

### Changed
- One radius family app-wide (10 chip / 14 control / 20 card / 28 sheet, with 2-6 only for fine detail) behind the existing shape names, so every screen shares the same geometry.
- Type scale collapsed from 23 ad-hoc sizes to about a dozen: half-steps folded into their neighbours and 12sp/19sp aligned to the caption/display tokens (582 sites, each shift <= 1sp).
- Queue rows dropped the redundant quick-remove button (still available in the row menu), giving the track title 48dp more room.

## [2.13.8] - 2026-12-22

### Changed
- Wrapped/Analytics redesigned after the reference Rewind screens: gradient hero with persona pill and radial Hi-Res purity ring, one sliding period indicator, medal-ranked top tracks with compact lower rows, 24-hour and 14-day charts with cached geometry animated in the draw phase, spotlight and highlight cards, and the share action as the single primary CTA.
- Analytics refreshes invalidate only the derived report; aggregation stays on Dispatchers.Default.
- Volume slider tracks the finger instantly and is drawn as a single line with filled span (no knob), matching the song time teller.
- Semantic design tokens added (`DesignTokens`: radii, spacing, type scale, glass/text alpha levels).

### Fixed
- Discord Rich Presence shows only the full active lyric line instead of a truncated multi-line combination.
- Mini player artwork no longer flashes the previous cover when changing tracks.
- The queue row menu can be dismissed with back or an outside tap.

## [2.13.7] - 2026-12-22

### Added
- In-app YouTube playlist browser: pasted/shared playlist links open a detail screen with ordered, filterable, incrementally paged tracks; Play All, Shuffle (displayed order untouched), Add to Queue and per-track playback, all decoupled from the current playback.
- "Updated X minutes ago" under the selected trending chart.
- Dedicated last-modified tracking for library files (Room v13 with MIGRATION_12_13).

### Changed
- Trending charts use per-chart timestamp freshness (60 min default) instead of calendar-day keys; sections refresh independently, visible/selected charts first.
- Chart caches aligned to a 15-min minimum, forced refresh bypasses memory and HTTP caches, failed/empty fetches keep the last good data, and the YouTube feed is Atom-first with a yt-dlp fallback and privacy-safe logging.
- Media-session custom commands (shuffle, repeat, favorite, fast-forward, rewind, stop/close) are authorized per command for trusted controllers only.
- LAN HTTP follows redirects manually with per-hop validation and drops credentials cross-origin; truncated chunked bodies and malformed headers are rejected.
- Downloads publish atomically (staged `.part`, fsync, rename) and SAF lengths are cross-checked; incomplete files are never reported as completed.
- Discovery candidate pools invalidate on taste changes, filter negative feedback on every path, and never record a failed refresh as fresh.

### Fixed
- Library `hasFileChanged()` no longer compares a modification time with the date-added timestamp.
- HTTP 401 is no longer classified as 403, and only a real HTTP 404 counts as a 404.
- Concurrent no-op MediaStore scans report incomplete instead of complete, and pruning runs under the scan mutex.
- Removed the obsolete empty `registerTrackForResolution()` API.

## [2.13.6] - 2026-12-22

### Changed
- Nav dock and its sliding active pill are glass: translucent fill with a top sheen and a hairline edge.
- Settings surfaces are glass (hero console, rail tabs, section cards, badges) with a refined group card: 24dp radius, 40dp icon tiles, 64dp rows, glass value chips, and a translucent search field.
- Album artwork slides horizontally between tracks instead of cross-scaling, and paused playback no longer shrinks the artwork.
- The karaoke lyric ticker hands off cleanly: the outgoing line keeps its fill while sliding away instead of snapping back.
- Mini player handoff uses only a fade plus a dock-anchored scale, removing competing transforms.
- YouTube searches with the same query and limit are coalesced, and upcoming tracks warm both mini artwork cache keys so track switches don't reload the thumbnail.

## [2.13.5] - 2026-12-22

### Changed
- The More Tools popover is anchored at the three-dot trigger again (DropdownMenu) while keeping the glass design: gradient glass fill, hairline edge highlight, blurred artwork tint and the short enter tween.
- Mini karaoke lyric preview now uses the white design: muted white base line with a bright white sweep.
- Closing the full player grows the mini player back out of the dock edge (bottom-anchored scale) so the sheet visibly converts into the mini player.

## [2.13.4] - 2026-12-21

### Added
- Listening habit tracking on the Wrapped analytics screen: current day streak, last-30-day listening time, plays and active days, and a 14-day activity strip, aggregated off the main thread from the timestamped play events already stored.
- Karaoke-style lyric sweep in the in-player lyric ticker, driven by the synced line timing and your karaoke offset.
- Pull the lyrics handle down to close the inline lyrics stage.
- Top Playlists browsing from Deezer charts in the online playlists tab.

### Changed
- Home page premium polish: one shared section-header style, consistent gutters and card radii, a richer hero card with cached highlight and gradient scrim, and a one-shot staggered entrance that respects reduced motion.
- Portrait full player matches the reference layout: handle-only header, Lossless pill centered between elapsed and remaining time, system volume row, "Playing on <device>" footer resolved from the real routed audio device, flat transport/action icons, larger artwork and icons, and a single-line progress bar that skips waveform extraction.
- More Tools menu is now a glass popover: blurred backdrop on Android 12+, gradient glass fill over the artwork tint, hairline edge highlight, and a shorter GPU-only enter animation.
- Transport prev/next act only on click; holding them no longer auto-skips a category.
- Up Next hides the implicit library queue when there is no explicit queue and shuffle is off; the queue is no longer capped at 500 entries, and "clear all" resets queue, shuffle order and return state in one place.
- Artwork preloading warms five tracks and track changes crossfade instead of flashing the previous cover.
- Low-RAM devices decode smaller artwork and drop the heavy artwork shadow.
- Deeper Discord Rich Presence recovery: retry backoff capped at two minutes and an immediate retry on a new activity.
- Deleting a track from the library now deletes the audio file (and its .lrc), including SAF documents.

### Fixed
- Lyrics appear in the notification and widget only when they are time-synced; untimed lyrics fall back to the artist line.
- Visualizer snapshot ring widened to 8 slots with more reader retries, reducing stale-frame fallbacks under concurrent reads.
- V4A effect chain covered by a regression test proving each effect changes the PCM when enabled and is bit-exact bypass when disabled.

## [2.13.3] - 2026-12-21

### Changed
- Portrait full player follows the reference layout: the header is only the centered grab handle (dismiss, output status and tag inspector stay as transparent 48dp hit targets), the transport and action icons are flat white, the artwork is larger with tighter corners, and the waveform is replaced by a sleek single-line progress bar with the Lossless quality pill centered between elapsed and remaining time.
- Added a system volume row and a "Playing on <device>" output footer to the portrait player, and spread the transport controls to the reference positions.
- Mini player to full player now opens and closes as one spring slide from the dock instead of a short bloom plus crossfade; the mini bar holds its place.
- Playback artwork preloading warms five tracks (current, next, three upcoming, previous) so rapid skips don't reload covers.
- Removed the action-row active orb, icon pop, spec-pill pop and More-tools icon animations; the line seekbar skips waveform extraction entirely.
- Discord Rich Presence caps reconnect backoff at two minutes and retries immediately on a new activity.

### Fixed
- Visualizer snapshot ring widened to 8 slots with more reader retries, reducing stale-frame fallbacks under concurrent reads.

## [2.13.2] - 2026-12-21

### Changed
- Portrait full player: the lyrics / DSP / queue row now sits close to the bottom edge like the reference layout; transport, seekbar and artwork stay put.
- Action row buttons are borderless at rest and show an animated orb, border and icon pop only when active.
- DSP pipeline now processes 24-bit and 32-bit PCM sources, with byte-order-correct output and raw-PCM visualizer tapping for formats without direct tap support.
- Audio analysis decimation now averages each stride bucket (box filter) instead of dropping samples.
- ReplayGain album-context detection is shared by single-deck normalization and dual-deck AutoMix, and treats an empty queue with shuffle off as album context.
- Visualizer procedural scenes start from deterministic seeds; Digital Matrix is capped at 48/24 columns to avoid gradient-cache thrash.
- Library song cards animate highlight colors and the playing indicator, with reduced-motion short-circuits.
- Upcoming queue materialization is bounded to 500 entries for the UI.
- CI workflows pin GitHub Actions to commit SHAs.

### Fixed
- Rewind report is always computed off the main thread, so opening the sheet no longer janks on moderate libraries.
- SAF audio tag write-backs keep a cache backup and restore the original if the in-place copy fails; overwrite is refused if the backup cannot be made.
- Duplicate-track deduplication now carries listening stats, bookmarks, play history and favorite state to the surviving track.
- Playlist restore no longer clears a working same-name playlist when the backup resolves to zero local tracks or online entries.
- Auto-tagging retry fallback now requires both artist and title (or an exact title) plus an audio extension, so similar titles are not mis-tagged.
- Party Link cancels an in-flight join or sync on disconnect/join and verifies guest role and room before applying host playback.
- Crash-loop reset relaunches in a fresh process via AlarmManager (with a direct-launch fallback) and kills the stale process.
- Sleep-timer jobs live on the application scope so they survive ViewModel clearing.
- ErrorBoundary applies its modifier to a wrapping Box.
- Intro cue detection accounts for the 6-second analysis seek offset.
- Analysis scanner resets stride state when the decoder output format changes.

## [2.13.1] - 2026-12-21

### Changed
- Portrait full player: the lyrics / DSP / queue row sits lower, with more breathing room under the transport controls.

### Fixed
- Ambient backdrop drift now respects reduced motion and the device performance budget instead of animating forever.
- Corrupt-database recovery no longer deletes the database when the quarantine copy failed; it preserves the original files instead.
- Exported M3U/PLS playlists no longer contain NAS / Subsonic stream credentials.
- A download whose final destination path is unresolved is rejected instead of saving an unplayable library row.
- The library integrity doctor no longer fabricates loudness, true-peak, BPM or key values; unmeasured fields stay unknown.

## [2.13.0] - 2026-12-21

### Added
- Full V4A-style DSP suite in a new FX tab: Playback Gain Control (AGC), FET Compressor, Spectrum Extension, Field Surround, Differential Surround, Headphone Surround+, algorithmic Reverb, Dynamic System+ (XBass / XClarity), Analog-X, Auditory System Protection, Speaker Optimization, and Master Output Gain / Channel Pan — all precompiled into lock-free snapshots, processed in real time on the PCM pipeline, and persisted per audio route.
- Dedicated Online playlists tab in Library with featured charts, live public-playlist search and a paste-a-link field that streams straight into the in-app player.

### Changed
- Library search now opens global online search, with a separate local-filter button kept beside it for inline filtering.
- Full player portrait controls sit about an inch lower, with the artwork stage absorbing the space below the Now Playing header; landscape is unchanged.
- The mini player can be dragged upward continuously into the full player while the screen behind recedes with the drag.
- Library song, album, artist and playlist artwork now loads immediately while scrolling instead of waiting for scroll to settle.

### Fixed
- FET compressor transfer curve is now indexed by linear signal level so gain reduction tracks the input envelope correctly.

## [2.12.5] - 2026-12-21

### Changed
- Bottom navigation and the mini player now share one hoisted dock-collapse animation with critically damped collapse/reveal springs, read only in layout and graphics phases so scrolling never triggers recomposition; the mini player gains a soft glass gradient, a 10dp shadow lift and a 38dp artwork thumb.
- Previous and Next taps in the transport bar now animate through the artwork carousel handoff instead of crossfading, and rapid taps queue behind an in-flight slide instead of dropping; Previous still restarts the current track past 3 seconds when it has not restarted in the last 2 seconds.
- Added a shared `ObsidianChoiceChip` with a frosted neutral idle state, accent-tinted selected state, animated colours that snap under reduced motion, press spring and `selected` semantics, and moved the sleep timer, speed control, folder, library tools, search, visualizer, DSP and Settings chips onto it.
- Queue search, lock and shuffle chips animate between neutral and active states with `selected` semantics, queue rows animate their highlight, border and title colours, and the fast-scroller thumb animates its width on the GPU layer instead of relaying out.
- More animated colour and motion polish across DSP and EQ cards, Home chart pills and discovery cards, search scope chips, the Settings rail, the quick volume button, switches, visualizer sheets and folder hierarchy.
- Panels and sheets share expand/exit spring tokens, the three-dot action menu is height-bounded and scrollable, and all new motion honours reduced motion while keeping 48dp touch targets.

### Fixed
- Artwork no longer flashes the previous cover when the carousel crossfades during a skip handoff.
- Queue pop-up, inline queue undo and library panels now use consistent enter/exit transitions and respect reduced motion.

## [2.12.4] - 2026-12-21

### Changed
- Finished the Apple Music-style pass across the remaining screens and sheets: cards, chips, form fields, dialogs and list rows now share frosted `surfaceContainerHigh` containers with 0.75dp hairline borders, accent-tinted selected states, and 48dp touch targets with spring press feedback.
- Now Playing shows Previous and Next buttons in portrait and landscape, with a skip nudge and the existing long-press category skip preserved; the play/pause button is now a dominant frosted-glass disc.
- Artwork swipe in Now Playing is full-page: the neighbouring cover pulls in from the edge and settles to centre instead of being clamped, with a rubber-band pull and reduced-motion snap at the ends.
- Tapping the lossless or audio-spec pill opens a redesigned Tag Inspector that animates out of the album backdrop with hero artwork and the full metadata superset; the USB chip opens the USB DAC inspector.
- Favourites update instantly across the player, queue, mini player, Home, Library, Search and lists, with serialized atomic database writes, single-pass batch updates, and rollback if a write fails.
- Sliders, switches and dividers now share one quieter hairline baseline across Settings, DSP and the visualizer sheets, and the mini player and queue rows match the flat hairline styling.

## [2.12.3] - 2026-12-20

### Changed
- The whole app now follows the Apple Music-style language: flat art-led rows and cards, hairline chips with neutral white text, and tighter section headers across Home, Library, Queue, Search and Playlists.
- Home drops the gradient chart hero for a flat header with a compact Refresh chip, restyled chart pills and a softer selected-chart card; search fields are borderless with a single hairline outline.
- Queue rows are flat with a soft highlight for the active track, the Now Playing queue card gets a subtle primary tint, and the Playing Next header is a bold display title.
- Global search results use art-led artist and album cards, flat track rows with a round play pill, and display-font section headers.
- Playlists are flat rows with display-font titles and quieter section headers; the playlist picker is a single soft card.
- The mini player matches the new language and lifts into the full player with a spring-anchored scale; the artwork carousel now drives next/previous by horizontal swipe.
- The full player shows "Made by Anuj", a tappable audio spec pill that opens the tag inspector, and the lossless pill keeps the gold bit-perfect styling.
- The tag inspector now shows the full metadata superset (codec, bit depth, sample rate, bitrate, channels, file size, loudness, BPM, key, source, path and all embedded tags).
- DSP Studio gains a parametric EQ section with a live response graph plus an RTA/meter dock for LUFS, true peak and phase.

### Fixed
- The mini player scrub dot can no longer crash on extremely narrow layouts when its radius exceeds the bar width.

## [2.12.2] - 2026-12-20

### Changed
- Now Playing has an Apple Music-style layout: glass header buttons, a bold title with an artist-only subtitle, a centered Lossless / Hi-Res Lossless quality pill, a large borderless white play button, a left-aligned lyric line with a chevron, and a borderless bottom action row.
- The three-dot menu is now a taller frosted popover with the track header, a hairline divider, roomier rows and a spring scale-and-fade entrance; Android 12+ keeps the player visible through it.
- The USB / DAC chip now appears only for USB or direct bit-perfect output, with the gold bit-perfect styling kept and the full technical spec preserved for accessibility.
- Play/pause, the active action orb, the quality pill label and the popover entrance now animate with spring motion and snap when reduced motion is on.

## [2.12.1] - 2026-12-20

### Changed
- The lyrics header now shows the album artwork settling in beside smaller song information, including Lossless / Hi-Res Lossless quality labels.
- The Now Playing audio spec pill is tighter and surfaces the lossless tier alongside the technical spec.

### Fixed
- Inline lyrics no longer paint a hard-edged dark rectangle over Now Playing; the panel is transparent and blends into the album-adaptive backdrop.

## [2.12.0] - 2026-12-20

### Changed
- Now Playing: lyrics expand in place inside the player, with the full lyrics panel (online fetch, custom search, sync offset, romanized/translation toggles, auto-scroll and tap-to-seek) instead of opening a separate surface.
- Now Playing: the three-dot menu is now an anchored frosted popover with grouped sections, an animated trigger and a spring entrance; the DSP action replaces Cast in the bottom capsule.
- Now Playing: the backdrop is now album-derived, blending a softly upscaled cover into the palette wash with readable chrome scrims; artwork swaps crossfade and a committed swipe settles continuously from the gesture.
- Now Playing chrome is neutral: centered plain lyrics, white seekbar, soft active capsule orb and an animated favorite burst.
- Navigation drops the redundant Player tab (the full player opens from the mini player); Drive Mode was removed.
- The theme system is curated to four identities - Studio Velvet, Auvelis Signature, Titanium Stealth and Pearl Daylight - sharing one neutral surface ramp, with a new preview-grid picker and matching quick swatches.

### Fixed
- Playback progress and the inline queue no longer fight the sheet drag while lyrics are open; back closes lyrics before the player.

## [2.11.1] - 2026-12-20

### Changed
- Restored the previous Auvelis UI design; the Mornye glass port was removed.

### Added
- Playlist detail now shows album artwork on each track row and uses the first track's cover in the playlist header instead of a generic icon.
- Home has a new Playlists & Albums shelf with its own Top / Mine / Albums selector, so chart playlists, your saved playlists and library albums can be picked and played without leaving Home.
- Auvelis Rewind / Wrapped now counts up its metric tiles and grows the 24-hour activity chart when it opens (both skipped under reduced motion).

### Changed
- Player tools pills now spring on press like the transport controls, without adding a per-pill animation effect.
- Home's Playlists & Albums shelf now composes cards only for visible items, so a large album library no longer allocates an entry per album on every library change.
- The online cover-art negative cache is now bounded, so many failed artwork lookups can no longer creep memory upward.

### Fixed
- The track options sheet (three-dot menu) now opens in its own window above the library content instead of rendering behind the track list.
- Dual-Deck AutoMix now starts fading the current song only once the incoming deck is actually playing, so the current song can no longer fade out into silence while the next deck buffers.

## [2.10.0] - 2026-12-18

### Added
- In-app online playlist browser: browse curated public YouTube Music chart playlists and search public Deezer playlists, then play them directly inside Auvelis. Search results are cached in a small LRU cache.

### Changed
- Track switching no longer pauses playback while a remote stream URL is being resolved; the new media item replaces the current one atomically.
- Crossfades now cap their fade-out and fade-in ramps (single-deck mode) so quick skips do not stall on a slow fade.
- The collapsing bottom navigation dock and MiniPlayer now use a springy return motion on scroll up while keeping the quick hide and reduced-motion snap.
- Home autocomplete suggestions and filter chips now enter with a staggered animation.
- Widget titles and subtitles now wrap to two lines instead of being clipped.
- Release signing keystore is now materialized from GitHub Actions secrets instead of being tracked in the repository.

### Fixed
- Reordering or replacing playlist tracks is now atomic in Room, so an interrupted write can no longer leave a playlist empty or half-updated.
- Corrupt database recovery now preserves every corrupt copy (timestamped) instead of overwriting an earlier backup.
- Expired scrobbles are dropped instead of being recorded as played.
- Backup export now refuses files over 5 MB, and duplicate playlist names inside one backup are renamed on restore instead of overwriting each other's tracks.
- DSP audio processor now pre-sizes its block buffers, avoiding a reallocation on the first audio callback.
- Impulse-response WAV import now rejects unsupported bit depths (accepts 16/24/32-bit only).
- Visualizer attach/replace/release now clean up failed or duplicate Visualizer instances without leaking native resources.
- Download filenames are sanitized after the final extension is applied.
- Drive Mode post-seek hold now uses a generation guard so stale timers cannot clear a newer hold.
- Milkdrop failed-preset tracking now updates its StateFlow atomically.
- Network reachability observer now registers its callback only after the ConnectivityManager lookup succeeds.
- DJ loop now guards against out-of-range beats.
- Audio fingerprint buffer sizing now accounts for FRAME_SIZE + HOP_SIZE.
- Tag editor artwork fetching now shares the app's OkHttp client instead of opening raw HttpURLConnection instances.

## [2.9.9] - 2026-12-17

### Changed
- Discord Rich Presence now combines the current synced lyric line with the next two lines in place of the artist/album line, falling back to artist • album before the first line, during instrumental gaps and for plain lyrics.
- When the playing track has public album artwork, the following synced lyric line is shown as the artwork tooltip. Presence refreshes on lyric line, seek and track changes.
- Discord Rich Presence now also shows artwork for offline/local songs. Discord can only render public images, so a track without a public artwork URL keeps its embedded cover in the app and Discord gets a verified title/artist cover instead of a blank card.
- The MiniPlayer now slides down toward the tab dock as the bottom navigation collapses, staying clear of the Search orb with a stable layout height and snapping instantly under reduced motion.

### Fixed
- Offline and local playback now prefer the file's own embedded artwork: while a readable local file exists and the device is offline, a cached online cover URL is no longer used and no new online lookup starts. Artwork lookup also accepts the only MediaStore row when the file name differs from the embedded tags.
- Discord Rich Presence now binds Discord's RPC service through its explicit component when it is resolvable (falling back to the package intent), and a connection that stalls before the handshake times out and retries instead of staying on Connecting. An installed Discord app that cannot be bound now reports "unavailable" rather than "not installed".

## [2.9.8] - 2026-12-17

### Changed
- Discord Rich Presence now shows the current synced lyric line in place of the artist/album line, falling back to artist • album before the first line, during instrumental gaps and for plain lyrics.
- When the playing track has public album artwork, the next synced lyric line is shown as the artwork tooltip. Presence refreshes on lyric line, seek and track changes.
- Discord updates are queued and coalesced to the latest playback state within Discord's update rate limit, keeping pauses and explicit clears in order.
- On phones, the bottom navigation dock now tucks away while scrolling down, leaving the Search button and MiniPlayer visible. Scrolling up, switching tabs or tapping Search brings it back, with reduced-motion support and tablet navigation unchanged.
- Duplicate online album-art lookups for the same track now share a single in-flight request, and a blank-cover lookup that already tried online providers no longer repeats the same lookup after a failure.

### Fixed
- Discord text fields are truncated to Discord's 128-byte UTF-8 limit without splitting multibyte characters or emoji.

## [2.9.7] - 2026-12-17

### Fixed
- Discord Rich Presence no longer shows the artist/album line twice on the Discord profile card. The artwork tooltip text duplicated the activity state line, so the image now carries no `large_text`.
- Artwork now loads only for the exact song that is playing instead of another track by the same artist. Online iTunes/Deezer results and MediaStore fallbacks verify title, artist and version markers (live, remix, acoustic, etc.), only verified matches or genuine misses are cached, and different versions of a song no longer share one artwork cache entry.
- Local files with embedded metadata and cover art now use their own offline artwork directly. Online lookup no longer steps in while embedded extraction is skipped during fast scrolling or waiting on a busy slot; iTunes/Deezer is only used after the local file has been fully checked and truly has no cover art.
- Discord Rich Presence no longer sends local files through an iTunes/Deezer lookup, so offline tracks keep their own embedded metadata instead of replacing it with a different online cover.

## [2.9.6] - 2026-12-17

### Changed
- Discord Rich Presence now resolves public HTTPS album artwork for every song: direct artwork URLs are trimmed and upgraded to high quality, local/placeholder art falls back to an async online cover lookup with per-track caching and busy-slot retries, and Discord is refreshed as soon as the art arrives.
- Play, pause and track changes are pushed to Discord immediately, and the RPC connection is pre-warmed as soon as presence is enabled so the first update no longer waits for the Discord bind handshake.
- Removed the 5-second progress resends. Discord keeps elapsed time from the activity timestamps itself, so Auvelis now only resends on real playback changes, seeks or artwork arrival, staying well inside Discord's update rate limit.

### Fixed
- Pausing now clears the Discord activity before sending the paused state, so the old playing elapsed timer is no longer left visible in Discord.
- Guarded against stale refreshes overwriting newly resolved artwork or a newer playback state.

## [2.9.5] - 2026-12-17

### Changed
- Enabled tokenless Discord Rich Presence for Auvelis with its Discord Application ID. The Rich Presence toggle and live connection status now appear in Settings, and playback is mirrored to the installed Discord app without a user token or companion app.

## [2.9.4] - 2026-12-17

### Changed
- Discord Rich Presence now works without a Discord user token or companion app. Auvelis binds the installed Discord app's own RPC service (`IDiscordRpcService`), performs the handshake and sends standard `SET_ACTIVITY` frames directly, replacing the 2.9.3 token-based Gateway connection. Presence mirrors title, artist, album, artwork and elapsed timestamps while playing, and clears when playback stops or the setting is turned off.
- Settings shows a token-free Discord Rich Presence toggle with live status (connecting, connected, Discord not installed/unavailable, error). The old saved user token is wiped from preferences on first launch after updating and is no longer collected anywhere.
- Presence requires Discord installed and signed in with Activity Sharing enabled in Discord's settings, and requires a Discord Application ID configured in the build; until one is configured the setting stays hidden.
- The in-app update check now uses the shared HTTP client, so it fails instantly when offline or in Offline Mode instead of waiting on connection timeouts.

## [2.9.3] - 2026-12-16

### Changed
- Discord Rich Presence now mirrors directly to Discord from Auvelis over the Gateway WebSocket using a user-supplied token — no Kizzy or DiscordRP companion app needed. Settings has a masked token field with an explicit Save button plus a live connection status; the token stays on the device and is excluded from backups.
- Supersedes the 2.9.2 note about not using Discord's Gateway or user tokens. Note: unofficial user-token use is outside Discord's official client scope and may put the account at risk; a warning is shown in Settings.

### Fixed
- Unit test coverage for the Discord activity payload (listening type, timestamps only while playing, artwork asset, 128-character truncation).

## [2.9.2] - 2026-12-16

### Added
- "Play Next" now has its own clearly separated section at the top of the queue with a header, count and tinted rows carrying a `PLAY NEXT` badge. Reordering, drag-and-drop and "move to top" stay inside their own section, and the Play Next split survives app restarts via the session snapshot.
- Promoting an upcoming track from its overflow (triple-dot) menu now marks it as a Play Next item so it appears in the Play Next section.
- Jamendo and Bandcamp links are now resolved in search/discovery (alongside the Amazon Music resolver).
- Discord Presence setting is back as a working toggle. Auvelis builds the Discord ACTIVITY payload (title, artist, album, elapsed/remaining time, artwork and deep link) and updates it only when the track, play state or 5-second progress bucket changes; it does not connect to Discord's Gateway or use user tokens, so companion apps can mirror it safely.

### Fixed
- Queue row triple-dot menu closed immediately due to the background dismiss handler; the menu now stays open until an action is picked.
- DSP sheet no longer derives its colors from album art, which could make controls hard to read; it always uses the app theme colors.
- Waveform playhead no longer jumps/teleports: the VSync interpolator keeps running in Reduced Motion, extrapolates smoothly across slow background ticks (up to 2s) and only snaps on real seeks or track changes.
- Link resolution for Jamendo and Bandcamp now uses the shared HTTP client with cancellation support.

## [2.9.1] - 2026-12-16

### Fixed
- Smart Shuffle could repeat an artist within the 3-track cooldown window when one artist dominated the remaining queue. The dominance-alternation path now respects the full recent-artist cooldown window instead of only avoiding the immediately previous artist.
- Robolectric SDK sandbox leakage: stale SimpleCache singleton and player leases across test classes caused FileNotFoundException and missing exo_media_cache bugs; added resetSharedCacheStateForTest() hard reset in test @Before/@After hooks.
- SecondPass DSP+visualizer budget overrun on CI runners: added warm-up loop and up-to-3-retry guard so occasional GC/scheduler pauses don't trigger false failures.
- Widget regression test 03: added settleInitialWidgetCreation() after createWidget to wait for the initial onUpdate coroutine before advancing the clock, eliminating the race that caused lastProgressPushElapsedMs to update spuriously.

## [2.9.0] - 2026-12-16

### Changed
- Release downloads are now per-CPU. Arm64 devices get a smaller package (~18 MB instead of ~24 MB) containing only arm64 native libraries and Python runtime assets; a universal package remains available for 32-bit ARM and every other device. In-app updates automatically pick the arm64 package on arm64 devices and the universal package elsewhere.
- CI builds, signs, checksums and publishes both packages, and fails the release if either package contains the wrong CPU architecture.

### Added
- Unit-test workflow runs the JVM/Robolectric suite on every push to `main`, with test reports uploaded when something fails.

### Fixed
- Removed dead build configuration: a Compose compiler stability file that did not exist, a disabled APK split block, and an unused build-script import. `buildSrc/build/` is now ignored by Git.

## [2.8.9] - 2026-12-16

### Changed
- Settings → Updates no longer shows the yt-dlp engine card, version strings, manual check/install buttons or network policy controls. yt-dlp now updates silently in the background (periodic worker plus startup check) with no user action; a legacy "Disabled" policy is migrated back to unmetered auto-update so hidden installs cannot get stuck on an old extractor.
- Removed the non-functional Discord Rich Presence switch and its unused payload code. Android Discord no longer lets music apps set Rich Presence directly, so the setting did nothing. Settings now states that Auvelis publishes title, artist, album, artwork and progress through the system media session, which companion apps such as Kizzy or DiscordRP can mirror to a Discord profile.

### Fixed
- In-app update check looked at the wrong GitHub repository (`Anuj816/obsidian-music-player-`), so update checks could never find a release. It now uses the real repository, `Anuj816/Auvelis`.

## [2.8.8] - 2026-12-15

### Fixed
- YouTube trending charts (Trending India, Global Top 50 and Viral Hits) stopped showing YouTube tracks because chart playlists relied on embedded yt-dlp extraction with a short 8-12 second timeout, and timeouts or extraction errors were silently turned into an empty list. Chart tracks now load from YouTube's fast public Atom playlist feed first (about 1 second, updating with YouTube's chart), falling back to yt-dlp with a longer 15-20 second timeout only if the feed fails.

## [2.8.7] - 2026-12-15

### Fixed
- Home trending/chart track rows: removed the duplicate Play button overlaid on the album-art thumbnail and replaced the five-button action strip with Play, Download and an overflow menu (Add to Queue, Artist Radio, Add to Playlist), so song titles are no longer squeezed on narrow screens.

### Added
- Queue overflow menu now includes "Remove Queue Completely" with a confirmation dialog. It clears the explicit queue, upcoming playback context, shuffle order/traversal, current track, position and queue state, the saved resume session (snapshot files, last-played and legacy resume prefs), dismisses any queue undo banner, resets the home-screen widget and playback tile to idle, and stops the playback notification/service without closing the app or recording a false skip. Library, playlists and listening/track history are preserved.

### Changed
- Full-reset persistence and guards: stale snapshot/last-played/queue/shuffle writers are discarded via a reset epoch, primary/backup/temp snapshot files and resume keys are removed atomically, autoplay refill, next/previous previews and progress/snapshot persistence no-op when there is no current track, cold-start tile restore requires a saved resume session, and widget updates are version-guarded so stale async updates cannot overwrite the idle reset.
- Playback service shutdown for the full clear uses a safe stop path (user-requested stop, pending notification callbacks cancelled, foreground/notification/self stopped) without `ACTION_CLOSE_APP`; `onDestroy`/`onTaskRemoved` snapshot writes are skipped when no track is active.
- Release signing: APKs are signed once with the release keystore (v1 + v2 + v3), CI verifies all three schemes with `--min-sdk-version 21` before upload, and each release now includes a `.sha256` checksum file.

## [2.8.6] - 2026-12-15

### Fixed
- Playlists mixed local and online songs no longer misbehave: adding appends after the last song in the list, removing an online song actually removes it, and moving a song up/down reorders the list you see instead of only its local half.
- Tapping a playlist with online songs starts playback immediately instead of resolving every stream URL first; the rest resolve as the queue reaches them.
- Deleting a song now also clears its playlist entries, listening stats, bookmarks and history, so no ghost rows or broken playlist positions remain.
- Rescanning duplicate files keeps playlists pointing at the surviving copy instead of silently emptying them.
- Backups now include online playlist songs, and restoring a legacy backup no longer wipes the online songs you already have.
- Download filename template `{trackNumber}` used to always write "01"; it now uses the real track number.
- "Retry tagging" no longer overwrites genre, year and track number with placeholder values.
- Startup crash-loop protection now resets the counter even when optional background warm-up fails.
- Shuffle context matching also compares album, so same-title songs no longer match each other.

## [2.8.5] - 2026-12-15

### Fixed
- Mini-player and bottom navigation dock turned washed-out near-white on dark themes, making the light title/artist text unreadable and letting screen content bleed through: both now tint a dark palette surface instead of lerping the near-transparent glass token with the accent.
- Home search bar action buttons were silently dropped by the text field (only the last icon rendered, jammed against the edge and duplicating the "Playlist Link" quick action): the recognize and paste actions now live in the same row and render correctly, and the duplicate playlist icon is gone.

## [2.8.4] - 2026-12-15

### Fixed
- Online playlist queue: online songs now play interleaved with local songs in playlist order (previously all local songs played first), appear in the playlist detail list, and tapping one plays that song with its stream resolved instead of falling back to the first track.
- Notification/lock-screen album art sometimes missing: the notification refresh is no longer suppressed when artwork JPEG encoding fails, and embedded-art decode failures now fall back to the artwork helper/placeholder instead of dropping the art.
- Button collisions: Queue header chips scroll horizontally on narrow screens; mini-player and bottom navigation are more opaque so scrolling content no longer bleeds through them; search-field trailing icons are narrower.

### Changed
- Cleanup: removed dead track-options sheet code, renamed the update-check model to `AvailableUpdate`, dropped unused DSP tab imports.

## [2.8.3] - 2026-12-14

### Added
- Mornye Apple Music-inspired glass design system: design tokens layered over existing themes, live ambient album-art backdrop, and reusable glass primitives (glass surface, squircle artwork, thumb-less scrubber, audio-quality pill, action pills, collapsing header).
- Frosted glass mini-player and bottom navigation dock; track options use the new frosted action sheet; Library album/playlist Play + Shuffle use stadium glass pills; DSP sheet uses a segmented glass switcher; Wrapped cards use glass surfaces; Queue header shows a live AutoMix status pill.
- Synced-lyrics sizing polish (larger active line/words) and marquee mini-player titles; artwork play/pause scale physics.

### Fixed
- Home quick-action buttons (Search / Playlist Link) no longer clip or collide on narrow screens.

## [2.8.2] - 2026-12-14

### Added
- Deep-link sharing (`auvelis://track/<id>` and web equivalents) and rich single-track share with embedded/local album art.
- Discord Rich Presence.
- GitHub auto-update check with an “Update Now” popup a few seconds after launch.

### Fixed
- Various Kotlin compile errors from the above features.
