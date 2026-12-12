# Design rules

The guarantees Goldenage Retro keeps for the people who use it. Every change must keep all of them; a change that
cannot is a design question to bring to me in an issue before any code is written. Each rule is backed by tests in this
repository.

## Your files and settings

1. **Your games, BIOS files and saves are read-only.** Scanning, art lookup, launching and removing a game from the
   library never change, move or delete a file. Removing a game removes a library entry, not a file.
2. **File Transfer only adds.** It creates new files in the receiving folder shown on the handheld and never overwrites or deletes what is
   already there. A file is published only once it has arrived whole and been verified.
3. **Emulator settings belong to the emulator.** Goldenage never silently rewrites an emulator's configuration and
   never replaces system graphics drivers. Optional controller profile delivery occurs only after an explicit user
   Android folder grant and explicit confirmation, preserving any custom user controls via backup and rollback.

## Your choices

4. **Every change saves itself.** No Save button. A favourite, a hidden game or a theme change is written at once,
   and a write that is still pending or has failed is shown as such, never reported as saved.
5. **Newer wins.** A late or retried write can never overwrite a newer choice.
6. **Updates never lose data.** A new version prepares the database alongside the old one and keeps the old one
   until the new one has started well; a failed upgrade always leaves a way back.
7. **Respect what the person started.** The app informs; it does not override a deliberate action (a recording, a
   selection, a game in progress).

## Honest behaviour

8. **Launching tells the truth.** Goldenage records that it sent a game to an emulator, never that the game is
   running. A game that cannot start (no emulator, a missing core) is refused before anything is sent, with what to
   do next.
9. **A broken service never blocks the library.** Home, the Library, launching and the Manual work offline, and a
   failing art source or network never stops browsing.
10. **There is always a way out.** Settings, Help, other apps and Android's Home choice stay reachable from every
    state, including the app's own safe mode after a bad start.

## Two screens and controls

11. **A missing second screen never takes the first one down.** Unplugging or losing a screen keeps the game and the
    launcher usable on the screen that remains.
12. **The running game is never restarted behind your back.** Moving things between screens never fakes a swap by
    restarting a game.
13. **One press, one action.** A controller press does exactly one thing, and opening or closing the on-screen
    keyboard never dismisses what you were doing.

## Security

14. **Keys stay where they belong.** A key or password is stored encrypted, sent only to the service it is for, and
    never written to backups, logs or exports.
15. **Everything from outside is untrusted.** Imported files, images, archives and server responses are size-limited
    and checked before use; paths can never escape their folder.
16. **No home-made cryptography.** Encryption uses Android's own primitives, through reviewed code in `core/security`
    and `core/peer`.

## The project

17. **Free, with no strings.** No paid services, no accounts, no developer registration. Optional services use the
    person's own keys.
18. **Look before you build.** Before a feature, protocol or parser is written, the published failures of similar
    systems are looked up, and each lesson becomes a rule with a test.
19. **A test must fail first.** A new check counts only once it has been shown to fail on the problem it guards
    against.
