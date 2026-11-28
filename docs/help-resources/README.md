# Help & Resources

The Android Manual reads this local catalogue on demand. Its seven categories work
offline; opening a third-party destination requires an appropriate external app and
usually internet access. Articles, videos, thumbnails and vendor PDFs are not bundled.

- `catalog.json`: attributed resource records and the reviewed HTTPS host policy.
- `categories.json`: category order and human-readable device labels.
- [Contributing](CONTRIBUTING.md): additions, review, corrections and retirement.
- [Sources](SOURCES.md): editorial scope and unresolved review holds.

Only the two JSON files enter the APK. Run
`python -B -X utf8 scripts/check_help_resources.py` from the repository root for
offline schema admission. A schema PASS is neither a link-availability result nor
device, playback or Cast qualification.

YouTube owns its Cast receivers and playback controls. GoldenAge opens the original
video and preserves the catalogue place; it does not claim to own a Cast session.
Device labels describe guide relevance and do not imply application compatibility.
RetroSearch is a separate Windows product and is not an Android dependency.
