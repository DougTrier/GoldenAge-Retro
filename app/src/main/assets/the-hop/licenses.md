# The Hop — Asset Provenance & Licensing

## Visual sprites (`app/src/main/assets/the-hop/*.webp`)
The turntable, tonearm, meter housing, control panels, lamps, button lenses, 45 adapter, paper sleeves and record
crate are original first-party GoldenAge Retro artwork, cut from the project's own "GoldenAge Records" turntable
sprite sheet by `scripts/build_hop_assets.py`. The record surfaces (`record-lp.webp`, `record-single.webp`) and the
three `sleeve-goldenage-*.webp` fallback sleeves are drawn by that script from arithmetic and contain no photograph.

No commercial album cover is included. The source sheet's row of sample album covers is never read by the script;
only the blank kraft sleeve, the blank black sleeve and the crate are cut from that row. Cover art shown in the app
comes from the listener's own audio files at run time and is not stored.

The only brand on the artwork is GoldenAge Records.

## Sounds
The Hop bundles no audio files. Its mechanical sounds are synthesised in the app when the turntable opens.

- **Owner:** GoldenAge Retro Project (Doug Trier)
- **License:** Apache License, Version 2.0 (see project root `LICENSE`)
- **Third-Party Restricted Media:** None
