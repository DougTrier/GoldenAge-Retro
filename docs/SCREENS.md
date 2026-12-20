# Screen arrangement and controller focus

**Applies to GoldenAge Retro 1.34.1.10 · build 54.**

Screen arrangement chooses where GoldenAge shows the Library, lower-screen Command Center decks (Library, BBS Smartmodem, Mechanical Typewriter, Time Machine Cockpit, Apps, Manual, Settings, plus Random Game, Collections, Discover, and Broadcast modal decks), companion details, and supported launches. If another app covers the companion display and stops `CompanionActivity`, interactive decks automatically fall back to the primary display until the companion screen resumes visibly (`onStart`/`onStop`). Controller focus chooses which screen receives the D-pad and buttons. Moving content or seeing it on a screen does not by itself mean that screen has controller focus. In full-screen game media (on either a single-screen handheld or a companion display), on-screen `◀` / `▶` controls, D-pad Left/Right and L1/R1 step through all available artwork, videos and manuals for the selected game without leaving full screen.

## Choose the screen you control

Touch the panel you want to use, or use your handheld’s own controller-focus controls when available. A focus lock can keep the controller on one panel even after you touch the other. If buttons appear to stop responding after using the second display, check that setting before changing the game’s emulator preference.

GoldenAge currently has **no dedicated controller shortcut to toggle focus between the top and bottom screens**. Its screen-arrangement settings do not provide that shortcut. This applies to the launcher; an emulator can have its own independent screen layout and controls.

## AYN Thor

Thor’s Focus Mode distinguishes Auto-lock, Top screen and Bottom screen. Check the AYN device controls for the mode you want. Device settings and firmware own this routing; GoldenAge does not silently change it.

For an optional button shortcut, the independent [Thor Pathfinder project](https://github.com/KaitonGxx/thor-pathfinder#-features) documents a Focus Mode action that toggles top/bottom or cycles the modes. This is a separate Thor-specific tool with its own setup and permissions. It has not been installed or qualified as part of this GoldenAge release. Do not assume its controls apply to the Retroid Pocket Duo or other devices.

When returning from a game, save and exit through the emulator when you intend to close it. Changing controller focus does not close or restart that game.
