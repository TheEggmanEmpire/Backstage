# Changelog

## 1.7.0

- **Shizuku Next:** setup offers one button, with name and icon, that leads to Shizuku Next. Installed Stellar and Shizuku versions keep working.
- **Play build:** no background audio playback by the agent, and no media playback permission. Pausing, skipping and seeking in other apps' players stays.
- Edge-to-edge display on Android 13 and 14 as on later versions.
- Smaller app through optimized resource shrinking.
- Fixed: setting up Debian or Ubuntu failed on Adreno 6xx to 8xx phones because the GPU driver download is gone. Setup continues with VirGL.
- Fixed: setting up Steam failed because the ARM64 Proton download is gone. Steam can install "Proton Experimental (ARM64)" itself, and starting a Windows game without it says so.
- Fixed: commands in Linux distributions with uutils coreutils, such as Ubuntu 26.04, returned no output.

## 1.6.0

- **Linux for the agent:** it runs commands, scripts and background jobs in the phone's Linux and reads, writes and edits files there. Every chat has its own workspace folder. Scripts can call the agent's phone functions with the command `phone`.
- **Phone folders:** each folder shared with Linux has a rule: full access, no deleting, or read only. What is deleted or replaced in "no deleting" folders goes to a Trash and can be restored for 30 days. Folders picked in Android's folder picker are protected against every Linux program, other storage only against the agent's own commands and file tools.
- **Your computers:** commands and files on Mac, Linux and Windows computers over SSH, with a host key you confirm.
- **Other Android devices:** pair phones, tablets and TVs over wireless ADB, then run commands, install apps, copy files and view their screens.
- **Agent browser:** opens pages, fills forms, runs scripts, downloads files and takes full-page pictures. You can take over a page to sign in.
- **Files in a chat:** share any files from other apps to a chat. Pictures are shown to models that support them.
- **Photos:** find photos by date, album or place, view, export and delete them. The Play build uses Android's photo picker.
- **Android system:** app, permission, network, battery and storage details, and single changes to them after your approval.
- **Also new for the agent:** on-device transcription of recordings, audio playback, scheduled notifications, deleting contacts, and MCP servers that run in the phone's Linux.
- **Menu:** in wide windows it stays open on every page. Backstage settings and Dextop settings are two groups with their pages inside.
- **Tasks and chats:** every task belongs to its own chat with its own files, Linux folder and browser page. A bar shows when the agent works in another chat, with buttons to open that chat or stop the task.
- **New look:** chat, screen controls, settings, history and automation use the same Material 3 Expressive design as the rest of the app.
- Settings has the new pages **Linux, files & browser** and **Computers & devices**. Commands, scripts and transfers ask for approval unless you turn on Auto for them.
- Fixed: the title of a new chat showed the result of the last task, such as "Failed".
- Fixed: omp sessions started by Backstage were told to use a command that does not exist there.
- New permissions, GitHub build: photos and videos, photo location and changing contacts, each requested only when you turn it on. Both builds: media playback in the background.

## 1.5.0

- **One start screen:** Home and Agent are one page. The live desktop and the per-app screens are at the top, the conversation below.
- **No navigation bar:** the bottom bar, and the side bar on wide screens, are gone. The menu button leads to Home, Task history, Automate, Linux and Settings.
- **Desktop on the start screen:** start it in the background or full screen, stop it and choose its resolution, whatever the agent's target is. Per-app screens have their size menu next to them.
- **Desktop options:** the app launcher, workspaces, orientation, custom resolutions and repair are on a page of their own, opened from the desktop's menu.
- **Back:** Linux, Settings and Desktop options lead back to the start screen. Opening Backstage from its icon returns to the page you left.

## 1.4.0

- **Menu:** the menu button also opens Home, Agent, Linux and Settings, next to Task history and Automate.
- **Per-app screen size:** a menu on Home and **Settings > Popups & per-app screens** set the size of the screen new per-app screens give their app: like this phone, small or large phone, tablet, tablet in landscape, or a custom size. Foldables also offer their inner and outer screen, so an app can use the inner screen's layout while the phone is folded.
- **DeX resolution** is a menu next to the desktop on Home and offers a foldable's inner and outer screen as well.
- **Pop-out size:** the same page sets how large per-app screens pop out: small, medium, large or as last used.
- Per-app screens show the app's icon next to its title.
- Popped-out per-app screens can be resized from both top corners, by dragging sideways or up and down, and can be made smaller than before.
- Fixed: the DeX popup stayed invisible while a per-app screen was popped out.

## 1.3.0

- **One Settings:** the agent's settings, the desktop's settings and the app's own are one list under **Settings**, with one search across all of them. The separate "Agent settings" page is gone.
- **One update checker:** **Settings > Updates** checks for, shows and installs updates. The second check on the app information page is gone.
- **One menu on every main page:** the menu button in front of the title opens Chat, Task history and Automate. The Agent tab opens straight into the chat, without the bar at the top.
- Every main page has the same single title row. In the chat, the title, status and chat buttons share one line.
- Backup and the setup checklist are together in **Backup & setup**. Version, source code and licenses are under **App information**.
- Agent links and widgets that opened the old settings page open the matching page in Settings.

## 1.2.0

- **Dextop updated to v2.0.0**, with its redesigned Home, Linux, Settings and setup screens.
- **One look for the whole app:** the Agent tab, popup chat, bubble, setup and widget screens use the same colours, type, cards and corners as the rest of Backstage. The bottom bar and the side rail stay in place when you change tabs.
- Chat, History, Automate and Agent settings are a segmented switch. The groups in Agent settings have icons.
- Colours follow your Android wallpaper theme on every screen.
- Fixed: the agent's screens ignored the app's Light and Dark setting. They now follow it at once.
- **Linux:** new Debian containers install from ready-made images, and an interrupted download continues where it stopped. Settings show the storage each container uses and can clear its caches. An encrypted keyring, security keys (FIDO) and an experimental macOS app runtime are available.

## 1.1.2

- **Hidden screens are now called per-app screens.** Saying "hidden screen" to the agent still works.
- **Home has tabs:** DeX first, per-app screens second. The second tab shows the open apps live; use them there, open more, pop them out, show them full screen or close them.
- **Popped-out per-app screens work like the DeX popup:** the same buttons in the same place (background, chat, Backstage, full screen, close), drag at the top, resize at the corner or with two fingers. They snap to the edges, remember their place and size, follow the popup shape setting and move out of the way of the keyboard.
- When you work with per-app screens and exactly one is open, it pops out by itself as you leave Backstage and returns when you come back. The setting **Pop out when leaving the app** covers both popups.
- The agent knows your open per-app screens and works in them. An app that is already open is used where it is instead of on a new screen.
- A blue frame marks the per-app screen an agent works in.
- The app list shows app icons, and per-app screens show the app's name instead of its package name.
- The per-app screens in the chat can be collapsed, like the DeX preview.
- Fixed: with the keyboard open, the chat left an empty strip above it and squeezed the input field. The previews make room while you type.

## 1.1.1

- **Hidden screens:** apps now open there directly. Backstage wakes the hidden screen and holds it awake, opens apps that also wait in the background on the phone, and switches to another kind of screen by itself when the first shows no picture. If an app still does not open, the message says why.
- The chat shows hidden screens live. Touch the picture to use the app, open it full screen, or pop it out into a floating window that you can move and resize.
- Open several hidden screens yourself: tap **+** in the chat and choose an app. Each screen runs one app and stays until you close it. The agent can open and close them too when you ask, whichever screen it works on. Up to 5 in total, including the agent's own.
- On a hidden screen the agent opens and controls apps without shell commands, so it no longer asks for approval to do so.
- An app that allows one window only moves from the phone's background to the hidden screen without asking, and goes back when that screen closes. If Backstage itself is stopped by Android meanwhile, that app is closed with the screen.

## 1.1.0

- **Hidden screens (experimental):** a fourth place for the agent to work, next to DeX desktop, Phone and Auto: a phone-sized screen of its own that is not shown. Choose **Hidden screen** in the chat or say "on a hidden screen". The chat shows a live preview. Needs Android 14 and Stellar, Shizuku Plus or wireless debugging. If a hidden screen cannot open, the task stops with the reason and never moves to the phone.
- Subagents can each work on a hidden screen of their own and act at the same time. An app that is open on the phone and allows one window only is taken over after you agree.
- Subagents can use another model or another configured provider. Settings has a **Model for subagents**.
- **Notification rules** (Automate tab): when an app posts a matching notification, run an instruction. A rule asks before it starts or starts after a countdown, and can answer through the notification's reply field after your approval. Needs notification access.
- **Device events** (Automate tab): start a saved instruction when Wi-Fi or a Bluetooth device connects or disconnects, charging starts or stops, or the battery runs low.
- **Routines** (Automate tab): save the steps of a finished task and replay them without the AI model, with blanks for values that change. Sensitive steps ask every time, and a replay stops when the screen differs. Routines can be pinned to the home screen.
- Tasks started by a notification ask before shell commands, web requests, links, calendar and alarm changes and connected MCP tools, whatever the Auto and confirmation settings say, and cannot change the agent's memory.
- New permissions: notification access and nearby devices (Bluetooth), both optional. GitHub build only: background location, for rules that name a Wi-Fi network.
- Hidden screens and named Wi-Fi networks are not available in the Google Play build.

## 1.0.9

- Open Backstage on the phone or the connected Samsung DeX monitor. Home offers a button to switch screens while the agent keeps working on the monitor.
- Reuse an existing DeX desktop for app launches, screen reads and input. Backstage leaves DeX running when you stop the agent and skips preview, restart and automatic recovery actions on that display.
- Includes the faster agent feedback and action sequence fixes from 1.0.8.

## 1.0.8

- Fast mode spends less time waiting after taps and gestures when Android has already reported a change. The agent still waits for the screen to settle.
- Screen waits check for changes that arrived while the model was thinking and take a final reading at the timeout. Large screens take less work to match against the previous view.
- Action sequences stop when a different window opens in the same app. Both engines report how many steps succeeded and remove secret text from the recorded steps.
- Agents sharing a screen can use the final listing from their own sequence without an extra screen request.

## 1.0.7

- Google Play build: no "All files access" permission. Linux sees only the folders you pick.
- The Google Play desktop starts with Stellar or Shizuku Plus. Full-screen and floating views use the Display over other apps permission. Backstage-play-agent can relay physical keyboard and mouse input, window layout and Back and Home actions with separate consent.

## 1.0.6

- **Subagents:** for requests with parts that can run side by side, the agent starts helpers that work in parallel and report back. It gives each its own task, sends them instructions, waits for their results and combines them in its answer. Up to 4 run at once. Not available with the omp engine.
- The chat shows a **Subagents** card while they work: each helper's name and colour, whether it is working, waiting or done, and its latest step. Tap a helper to see its task and every step. The card stays in the task's history.
- Subagents that need the screen take turns with the main agent on it, one action at a time, each with a cursor of its own colour and name. Questions and approvals from a subagent show its name.
- New free models without an account: Pollinations (openai-fast) and LLM7 (gpt-oss 20B, Mistral Nemo, Codestral). They are added to existing Free models selections.
- Free Auto ranks by the Artificial Analysis Intelligence Index v5 and gives less weight to context size and vision. A free model that has used up its allowance is treated as rate limited.

## 1.0.5

- Free Auto no longer hangs on a model that does not answer: after 60 s it moves to the next model and benches the silent one for 5 minutes.
- Requests with screenshots go to free models that accept images first. A model that rejects an image is skipped for image requests from then on, without using up a retry or being benched for text.
- A free model whose quota is used up sits out as long as the provider asks (up to a day) instead of being retried every 10 minutes, and its long wait no longer delays switching to another model.
- Settings → Backup & about has a **Get it on GitHub** button that opens the Backstage repository.
- Google Play build: no built-in Wireless debugging pairing; the desktop gets its access from Stellar or Shizuku Plus.
- Fixed the wake word's **Resume** notification after a restart on Android 15 and later.

## 1.0.4

- New **Free models** provider: free models from KiloCode and OVHcloud, no account or key. It can be switched off in Settings → AI provider. These providers may log prompts and use them for training.
- **Free Auto** sends each request to the best enabled free model, ranked by intelligence score, context window and vision, and moves to the next one when a model is rate limited or fails (up to 3 times). Requests with screenshots skip text-only models. Settings shows the current order.
- A fresh install starts with Free models and Free Auto, so tasks work before any provider is set up. Existing installations keep their provider; Free models start switched off there.
- Model lists in Settings and setup show each model's context window and whether it accepts images.

## 1.0.3

- Fixed updates failing with "INSTALL_FAILED_INTERNAL_ERROR: Session files in use": Android's install confirmation opens only once per update, either directly or from the notification, never both.
- The update box in Settings → App info shows the new version as soon as one is found, also when the daily background check found it. It refreshes when the app returns to the foreground and when the page opens.

## 1.0.2

- Black desktop recovery: before a task on the desktop (chat or scheduled), Backstage checks the desktop's picture and restarts the desktop when it runs but shows only black. During a task, the agent restarts it with `desktop_restart` as soon as a screenshot comes back black.
- The in-app desktop preview refreshes itself when it stays black, and has a **Refresh picture** button.
- Setup walks through the AI provider and desktop access step by step, with download buttons for Stellar and Shizuku Plus.
- ChatGPT sign-in shows numbered steps with a copyable code, clearer network errors and **Retry**, and lists the models your ChatGPT plan offers.
- Play build: the desktop's Start button names what is missing (Stellar or Shizuku Plus, its permission, or the desktop accessibility service) with buttons that fix it. Backstage-play-agent runs skill scripts and omp subagents.

## 1.0.1

- In-app updates: Backstage checks GitHub for a new release at start and once a day and notifies you. Settings → Agent → **Updates** shows the installed and latest version, **Check now** and **Update**.
- **Update** downloads the arm64 APK, verifies its SHA-256 and signing certificate, and installs it. If Backstage may not install apps yet, it opens Android's *Install unknown apps* setting and continues when you return.
- The update dialog on the Dextop Home screen installs the update directly instead of opening the browser.

## 1.0.0

First public release.
