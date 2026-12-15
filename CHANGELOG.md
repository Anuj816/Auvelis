# Changelog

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
