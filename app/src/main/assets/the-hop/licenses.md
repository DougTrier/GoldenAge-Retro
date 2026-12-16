# The Hop — Asset Provenance & Licensing

## Visual sprites (`app/src/main/assets/the-hop/*.webp`, `low-angle/*.webp`, `cd-player/*.webp`, and `tape-player/*.webp`)
The overhead walnut turntable, tonearm, meter housing, control panels, lamps, button lenses, 45 adapter, paper sleeves,
record crate, the low-angle brushed-silver turntable sprite components (`low-angle/*.webp`: silver chassis, acrylic
dust cover, direct-drive platter, vinyl discs, spindle, 45 adapter, S-shaped tonearm, gimbal, cue lever, power/strobe
dial, buttons, and GoldenAge Records nameplate), the studio-lit vinyl LP surfaces (`vinyl-gloss-blank.webp`,
`vinyl-rings-2.webp`, `vinyl-rings-3.webp`, `vinyl-rings-4.webp`, `vinyl-rings-5.webp`), the GoldenAge Digital
portable CD player sprite atlas (`cd-player/*.webp`, manifest `cd-player/manifest.json`, source SHA-256
`f43618a364a47c4dff5ea6342121c7917c3db9ce54c04f40a2ec468ca2029eee`), and the GoldenAge Tape portable cassette player
sprite atlas (`tape-player/*.webp`, manifest `tape-player/manifest.json`, source SHA-256
`5621e5a694c29b0be099a1152e1885cc2db38d6b0e2da1147730c01862269cb8`: charcoal/champagne portable cassette deck, smoked
acrylic hinged door, drive spindles, head/capstan/pinch roller, cream/clear/charcoal cassette shells with masked reel
windows, hubs, wound tape packs, hinged cassette cases, unfolded J-card, counter, LEDs, and controls) are original
first-party GoldenAge Retro artwork.
The fallback record surfaces (`record-lp.webp`, `record-single.webp`) and the three `sleeve-goldenage-*.webp`
fallback sleeves are drawn from arithmetic and contain no photograph.

No commercial album cover is included in the APK or asset pack. Local embedded art, unambiguous folder sidecar covers,
user-selected manual overrides, and optional user-enabled Cover Art Archive thumbnails are handled strictly on-device
at run time and are never bundled into the APK, exported themes, backups, or BBS shares.

The only brands on the artwork are GoldenAge Records, GoldenAge Digital, and GoldenAge Tape.

## Sounds
The Hop bundles no audio files. Its mechanical sounds are synthesised in the app when the turntable opens.

- **Owner:** GoldenAge Retro Project (Doug Trier)
- **License:** Apache License, Version 2.0 (see project root `LICENSE`)
- **Third-Party Restricted Media:** None
