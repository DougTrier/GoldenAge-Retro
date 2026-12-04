# GoldenAge Retro 1.33.0.0 · build 26

Local release candidate. The published download is listed in the [README](../../README.md#install).

- An emulator permission dialog can take focus immediately after Play. GoldenAge keeps an accepted handoff acknowledged while its launch report is written.
- Panda3DS library import checks the size and structure of the complete saved mapping before replacing the previous one.
- The Java ME converted-folder picker remembers the selected emulator edition across activity recreation. GoldenAge scans with the picker's temporary access and takes persistent read access only when committing a valid link.

See the [build 25 notes](build25.md) for the emulator setup requirements inherited by this build.
