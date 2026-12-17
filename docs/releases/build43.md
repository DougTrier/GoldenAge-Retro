# GoldenAge Retro 1.34.0.1 · build 43

[Download Build 43 and verify the checksum](v1.34.0.1.md). This update fixes a freeze that could affect both The Hop and the game library during large network music scans.

GoldenAge handles ordinary rotation in the main and companion windows while keeping the current screen open. If Android recreates the activity, the launcher restores the destination without replaying a spin or launch. The Hop can reselect a track still in the loaded library without automatically starting playback.

- Select **Search** on the player or in the music library. Type the start of a word from the artist, album, album artist or track. Combine words to narrow the results. Select a track to play it or use Previous and Next to move through 40 matches at a time.
- **Games** returns to the game launcher. **Deck** closes the music drawer. On Vinyl, press Start to play or pause and Stop to return the arm to rest.
- In the 3D crate, the album and disc have their own space above the controls. **Return to Crate** puts both away without loading a track.
- On dual screens, **Swap Screens** is beside **Controls** on the main transport row. Tap it again to restore the previous arrangement.
- Reopening the music drawer during a session restores the source, view and shelf position. Loading another album brings it into view. CD and cassette decks use their own cases. On dual-screen devices the artwork stays on the shelf and the meters have the left column.
- Network folders such as **CD1** and **Disc 2** take the name of their parent release. A title-first filename uses the trailing artist when the album folder confirms it.
- Companion Game Details gives unused metadata space to the controls above Play and reapplies the companion screen's immersive mode when the dialog gains focus.
- For a saved server, choose **+ Add Folders**, open the share and use **Open** to browse into a folder. Check any combination of subfolders. **Select all here** selects the folders at this level. **Review** lists selections across locations. Choose **Add** to save together and start scanning. Existing roots are kept and each newly added folder can be rescanned independently.
- Hold Y for 400 ms in The Hop and say an artist, album or track. Release to search the music index. A quick Y tap on the player keeps the existing deck action. Voice search uses the existing microphone and speech-service permissions. Leaving The Hop restores the normal Library controls.
- Search covers local music and indexed tracks in enabled network roots, including tracks beyond the visible library page. A first upgrade builds a full-text index of existing network rows. Search does not walk network folders.
- The launcher uses indexed metadata instead of opening network audio files for embedded thumbnail art. Cover updates target the affected album. Automatic online enrichment remains optional and has a bounded queue.
- Playback takes priority over background art and indexing. Leaving The Hop cancels outstanding scans and artwork work. Scans retain committed progress.
- When a network connection needs authentication, the launcher releases the file and connection monitors before reading the vault. A retired connection cannot enter the pool after a delayed sign-in.

On dual-screen devices, Search opens the same Typewriter from either display when enabled. Games stays before the optional download buttons so it remains in place as you change tracks.
