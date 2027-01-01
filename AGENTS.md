# AGENTS.md — Auvelis
Updated: 2027-01-01

## Goal
- Auvelis Android music player: playback, downloads, DSP/EQ, premium UI. Ship via
  pushed version tags only when user authorizes.

## Current state
- `v2.17.12`@`7c16e0a` shipped verified (build+tests success, assets published).
  Tests on main green at `68f5c8b`; known flakes only otherwise (visualizer
  torn-read `test09`, Robolectric NPE, download-session count :270).
- Unreleased on main: analytics gate-fed dual-store registration; lyrics
  Mornye-style picker (frozen snapshot, pre-allocated per-provider rows,
  on-demand fetch cap 4, settle+confirm) + AMLL/LRCMux providers; full-area
  lyrics (bars moved into picker TOOLS, floating source pill, 26sp type,
  distance blur API31+, drift collector removed — spring on line change only);
  placement-drag stale-state fix; CHANGELOG backfilled 2.17.0–2.17.12.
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
