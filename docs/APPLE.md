# brdzai Apple apps: developer notes

## Install on an iPhone (from Xcode)

Needs a paid Apple developer account, Xcode, and the iPhone connected by cable.

The project (`brdzai.xcodeproj`, generated from `project.yml` by XcodeGen) takes its signing team
from the environment variable `BRDZAI_TEAM_ID`. Xcode opened from the Dock doesn't see it, so either
pick the team by hand (step 3) or start Xcode with the variable (see "Keeping the team" below).

1. **Open the project:** from the repo root, `open apple/brdzai.xcodeproj` (or File > Open in Xcode).

2. **Scheme and destination.** At the top centre of the window is something like
   **brdzai-macOS › My Mac**: two pop-up menus side by side.
   - Left part (the scheme): choose **brdzai-iOS**.
   - Right part (the destination): choose your iPhone by name, at the top under "iOS Device".
     Not a model name such as "iPhone 18 Pro" further down: those are simulators, and ⌘R then
     runs the app in a simulator window on the Mac, not on the phone. If your iPhone isn't there:
     - unlock the phone and check the cable;
     - if the phone asks "Trust this computer?", tap Trust;
     - if it shows "Preparing…" or "Copying shared cache", wait: a one-time step the first time.

3. **Signing.**
   1. In the left sidebar, click the blue **brdzai** project icon at the top.
   2. In the middle pane, under TARGETS, select **brdzai-iOS**.
   3. Open the **Signing & Capabilities** tab.
   4. Keep "Automatically manage signing" checked; under **Team**, choose your developer team.
   5. The Bundle Identifier comes from `apple/Config/Base.xcconfig` (`com.example.brdzai`). To use
      your own, put `PRODUCT_BUNDLE_IDENTIFIER = com.yourname.brdzai` in `apple/Config/Local.xcconfig`
      (not committed) and regenerate the project. After a moment there should be no red errors.

4. **Run:** ⌘R (or the ▶ button). Xcode builds, installs on the phone and launches the app.

5. **First time only**, the phone may refuse to open it:
   - "Developer Mode required": on the phone, Settings > Privacy & Security > Developer Mode, turn it
     on, restart when asked.
   - "Untrusted Developer": Settings > General > VPN & Device Management, tap your developer
     profile, tap Trust.

   Then ⌘R again.

   **Black screen, and Xcode's title bar stays on "Launching brdzai":** Xcode's debug launch didn't
   finish and holds the app suspended. Quit Xcode (or press ■ Stop), swipe brdzai away in the
   phone's app switcher, and open it from the home screen. Once installed, the app doesn't need Xcode.

6. **In the app:** Settings > your server's address (e.g. `https://brdzai.example.com`), then sign in
   with your morsor username and password. Each device gets its own token.

### Keeping the team

A team picked in step 3 lasts until the project is regenerated: the `bin/ios` and `bin/macos` scripts
run XcodeGen, which puts back `${BRDZAI_TEAM_ID}`. To avoid picking it again, put
`export BRDZAI_TEAM_ID=<your team id>` in your shell profile and start Xcode from a terminal (quit
Xcode first: a running Xcode keeps the environment it started with):

```
open --env BRDZAI_TEAM_ID="$BRDZAI_TEAM_ID" -a Xcode apple/brdzai.xcodeproj
```

The team id is under Membership details at developer.apple.com/account.
