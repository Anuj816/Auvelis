# AGENTS.md — Auvelis
Updated: 2027-01-01

## Goal
- Auvelis Android music player: playback, downloads, DSP/EQ, premium UI. Ship via
  pushed version tags only when user authorizes.

## Current state
- `v2.17.14`@`69278f8` shipped verified (build+tests success, assets published,
  YT Innertube fast start/search, concurrent early-commit lyrics, smooth
  adapted background). v2.17.13@`f471edc` before it. Known test flakes only (visualizer torn-read
  `test09`, Robolectric NPE, download-session count :270, notification art :287).
- Landed in 2.17.13: analytics gate-fed dual-store registration; Mornye lyrics
  picker + AMLL/LRCMux; full-area smooth lyrics (drift removed, distance blur,
  floating tonal pill); play-while-downloading; Amazon bot-UA resolver;
  Poweramp/Mornye EQ (vertical faders, master switch, curve capture);
  paused artwork shrink 0.92 + no skipped player animations; tag-sheet fixes.
- Local-only commits ahead of origin (NOT pushed): selection dock placement,
  Home/Discover header-rhythm comfort pass, dock-aware bottom inset fix
  (collapsed nav dock blank band above mini-player in Library/Queue),
  bounded pure-function memo batch (normalizeText/splitArtists choke points,
  PreparedTrackFeatures cross-call memo, match-scoring + lyrics normalizers),
  Mornye lyrics providers (LyricsPlus/lrc.red/LyricsHub/Genius, Kugou pc fix,
  Paxsenix Zarz fallback) + provider language alternates with switch-button
  selection sheet showing per-provider lyrics previews; discovery always
  collects every tier (bounded deadlines) incl. unverified results tagged
  in the sheet, fastest verified result remains the default winner.
- 2.18.0 release: tag v2.18.0 currently points at `42f6448` (build green +
  assets published). Post-tag main commits (`73ca076`..`f2f4560`) add: single
  proven awaitEachGesture nav detector (replaced 3 competing gesture paths),
  Mornye compact mini-player (art38/btn40/seekbar hidden when folded), mini
  forward/next button REMOVED (swipe/queue only; MiniPlayerGestureArbitrationTest
  updated), Discord 45s heartbeat + CONNECTED re-assert, palette tween 220ms +
  mini prewarm, folded CompactCircles composed ONLY when fullyFolded (alpha-0
  circles were still hit-testable over resting slots = dead-touch bug).
  Nav Compose drag test de-flaked: rapid-swipe removed from Compose (velocity
  math covered by pure resolveNavDragSettleIndex tests); tap + right-drag +
  vertical rejection + integrated-search click remain. TODO after green: move
  v2.18.0 tag to f2f4560 and confirm rebuild; device-check mini<->full transition
  skip (drag-offset vs slideOut double transform in FullPlayerSheet).
- Nav reliability pass (2.18.0 tag moved): replaced the overlay gesture stack
  with the proven single `awaitEachGesture`+slop+vertical-reject detector on the
  pill stage (delta-slot math, resolveNavDragSettleIndex); miniplayer gains real
  `compact` layout (art 38/buttons 40, seekbar hidden) driven by isDockCollapsed,
  forward/next button removed; Discord presence gains 45s heartbeat + CONNECTED
  re-assert. `v2.18.0`@vc75 release build green; tests watch nav gesture.
- Local-only `482ce83` (NOT pushed): nav reverted from Mornye replica to old
  Material design (detached search orb, no magnifying lens, plain tonal pill,
  outlined unselected glyphs); miniplayer collapse-shrink moved to draw-phase
  scale (was per-frame relayout glitch). Note v2.17.15 shipped the Mornye nav.
- Local-only nav rebuild from scratch (Mornye source port): MornyeBottomBar/
  MornyeTabBar/MornyeSelectionPill/MornyeGlassPress + liquid_glass_widgets
  1.30.0 ios27 presets ported to Compose (Search = last destination inside
  capsule, held lens, fold-to-circles morph, capture-based frost/refraction);
  miniplayer collapse shrink is now uniform scale (content actually shrinks)
  inset to clear folded circles. NOT pushed yet in this state.
- No local Android SDK/Kotlin toolchain: CI is the only compile/test gate.

## Key paths
- `app/src/main/java/com/anuj/obsidian/ObsidianPrimaryContentHost.kt` — pager pages,
  `dockAwareBottomBarInset`, nav collapse state
- `app/src/main/java/com/anuj/obsidian/ui/screens/library/LibrarySongsTab.kt` — song list
- `app/src/main/java/com/anuj/obsidian/data/remote/MusicApiStreamResolver.kt` — stream probing
- `app/src/main/java/com/anuj/obsidian/data/remote/unified/` — phased lossless resolution

## Decisions / constraints
- Do not push/release without explicit user go-ahead. Never modify release signing.
- APK/DEX work: MT Manager MCP first (never jadx/apktool CLI). Native: r2mcp, level ≤2.
- Scratch only under `tmp/`; durable scripts under `scripts/`; outputs under `artifacts/`.
- Player customization is WIP-tagged in Settings; lyrics panel chrome not customizable.
- `animateScrollToItem` has no `animationSpec` param in Compose BOM 2025.04 — do not re-add.

## Next steps / blockers
- On push go-ahead: bump version, tag, verify Build APK + Unit tests + release assets.
- Device glance pending: collapsed-dock blank band, selection dock seam, lossless feel.
