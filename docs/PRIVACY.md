# Backstage privacy policy

Last updated: 30 December 2026. Applies to Backstage.
Publisher: TheEggmanEmpire. Source and contact: [project repository](https://github.com/TheEggmanEmpire/Backstage).
Do not post private information in a public GitHub issue.

## What Backstage does with information

Backstage provides an Android desktop based on Dextop and an optional AI assistant. There is no Backstage account,
Backstage cloud backend, advertising service, or Backstage telemetry. Backstage does not sell personal data.
The absence of a Backstage backend does **not** mean that no data leaves your device: features you enable can
communicate directly with providers, websites, other apps, and MCP clients or servers you choose.

### Desktop and optional agent control

In the all-in-one build from GitHub, Backstage's accessibility service provides both the desktop and agent screen
control, after disclosure and consent. The Google Play build runs its desktop in a foreground service with Stellar
or Shizuku Plus. The separate Backstage-play-agent app provides optional desktop input and agent screen control
through Android Accessibility, with separate consent for each. When you allow desktop input, the companion shares
physical keyboard input, mouse input and window layout information with Backstage on the device during desktop
sessions. It can perform Back and Home actions. You can turn off desktop input or revoke screen control consent
in Backstage-play-agent, or disable its service in Android Accessibility settings.

When you enable agent control and start a task, the agent can receive visible text, controls, window/app identity,
and, when vision is enabled, screenshots of the selected display. Screen content may contain messages, contact
details, documents, location, financial or health information, and other sensitive information from other apps.
The agent sends relevant context to your selected AI endpoint to produce responses and determine actions. You
choose the desktop, phone or per-app screen target. Turning off the relevant accessibility service stops its screen access.
Stellar and Shizuku Plus provide local desktop privileges. The GitHub build also supports Dextop's embedded
wireless debugging.

### AI providers and user-chosen endpoints

Your requests, relevant conversation context, tool results and enabled vision images go directly to the endpoint
you configure. Available provider configurations include Anthropic, OpenAI, Google Gemini, OpenRouter, DeepSeek,
Venice, OpenCode Go, Ollama and custom OpenAI-compatible endpoints. An aggregator or proxy may forward data to
additional providers. Your API key is sent to the endpoint configured for that provider for authentication.
Backstage does not independently receive these requests or keys.

Provider retention, logging, training, processing locations and deletion procedures depend on your provider,
endpoint and account terms. Backstage cannot promise that a provider discards requests or never uses them for
training. Review the actual endpoint operator's privacy policy before use. Self-hosting may keep AI processing
on your device or local network, depending on where that endpoint runs.

### Optional device features and connections

- **Voice:** microphone access is used for voice input and optional wake-word detection. Wake-word recognition
  uses Vosk locally after downloading a model from alphacephei.com. Push-to-talk prefers Android on-device
  recognition when configured and available, but can fall back to the installed speech recognition service;
  that service may send audio to its operator. Spoken replies use the installed text-to-speech engine, which
  may process text remotely. Transcribed task text may be sent to the selected AI endpoint.
- **Device tools:** with applicable permissions and user-enabled tools, tasks can access location, contacts,
  calendar events, installed-app information and device status. Relevant results can enter AI context or be
  returned to an authorized MCP client. Grant only permissions needed for your tasks.
- **Photos and shared files:** with photo access (GitHub build), tasks can list, view, copy and, after your approval and
  Android's own confirmation, delete photos and videos. Finding photos by place reads the location stored in the
  picture on the device. In the Play build, tasks only see photos you pick. Files you share with Backstage are copied
  into the chat's private folder and removed with the chat. A picture or file content the agent opens goes to your
  selected AI endpoint.
- **Recordings:** transcription runs on the device with a downloaded speech model. The text can then enter AI context.
- **Linux and folders:** commands and files of the agent's Linux work stay on the device unless a command sends them
  somewhere. Linux sees only the phone folders you pick, or the whole shared storage if you allowed that. The Trash
  for deleted files is in app-private storage or beside the protected folder; entries are removed after 30 days.
- **Your computers:** if you add one, its address, user name and password or key are stored on the device and used only
  to connect to it over SSH. The output of commands and files read there can enter AI context. A settings export
  contains these credentials in readable form.
- **Other Android devices:** the agent searches the local network for devices with ADB debugging only when a task uses
  this. Commands, files and screenshots go directly between the devices; output and screenshots can enter AI context.
  The key other devices trust is kept in the phone's Linux.
- **Agent browser:** pages the agent opens are loaded directly from their sites, which receive your IP address and set
  cookies in the agent's own browser. Addresses in your local network are refused unless you name them; because Android
  does not report every redirect and connection, this lowers the risk that a hostile website reaches your network but
  does not rule it out. You can clear the browser's cookies, website storage and cache in Settings.
- **Notification rules:** with notification access, Backstage reads incoming notifications on the device to match
  them against your rules. Only a notification that matches is passed to a task: its app, title, sender and text,
  with recognized one-time codes masked, then go to the selected AI endpoint. A reply is sent through the
  notification's own app after you approve it. Without rules, no notification content is passed to a task by this
  feature. You can revoke notification access in Android settings.
- **Device events:** when you create such a trigger, Backstage watches Wi-Fi, Bluetooth, charging or battery state on
  the device. Naming a Wi-Fi network requires location permission including background location (GitHub build only),
  because Android protects network names with it; Backstage does not use it to track your position.
- **Routines:** saved steps contain app names, visible labels and text typed during the recorded task. Text recognized
  as private is left out. Routines stay on the device and are part of a settings export.
- **Search and web:** searches go to your selected search service (including optional Kagi or a custom engine).
  Opening links, importing skills from URLs/GitHub, provider model discovery, and downloading optional models
  contact the relevant hosts. Weather lookups can send a place or coordinates to OpenWeatherMap. Update
  checks contact the project's GitHub releases; desktop Linux-image downloads contact their hosting services.
  Remote hosts can receive your IP address and ordinary request metadata.
- **MCP and automation:** the optional local HTTP MCP server uses a bearer token and binds to loopback by
  default. Enabling LAN access allows token holders on the network to call enabled tools and receive their
  results. MCP servers you run in the phone's Linux are programs with the access of that
  Linux. Configured remote MCP servers receive the tool arguments you authorize and return results that
  may enter AI context. Local broadcasts and automation integrations can also exchange task data. Disable
  unused connections and keep tokens private.
- **Desktop integrations:** Dextop's Cast and other optional integrations communicate with the chosen devices
  and their service operators. Apps run inside the desktop have their own privacy practices.

### Reporting an AI response

Long-press an assistant response or question in the main or popup chat and choose **Report response**. Choose a
category and optionally add a note. **Save report** stores a local flag without sending it anywhere. Reports
contain a generated report ID, time, optional task reference, category, the selected response and your note.
They do not automatically include the rest of the conversation, screenshots, settings, API keys or MCP tokens.
The response or note can themselves contain sensitive information; inspect the preview before sharing.
Very long responses are explicitly marked as truncated in the stored report and preview.

After saving, you can share the exact preview through Android's share sheet, email an address you configure,
or separately email your provider's reporting address if you configure one. The maintainer address defaults
to blank, so the default action opens the share sheet. There is no automatic submission, provider moderation
API, or delivery receipt. Email/share applications and recipients process the data under their own policies.
Opening an email composer or share sheet does not prove a report was sent. **Saved reports** in the same
message menu lets you reopen, share or delete local reports. Recipient addresses are stored locally too.
Deleting a local report does not delete a copy you already sent to someone else.

## Local storage, retention and deletion

Settings, chat threads, task history, agent memory, schedules and imported skills are stored in app-private
storage. Backstage attempts to encrypt API keys and integration tokens with an Android Keystore key. The current
implementation also accepts legacy plaintext secrets and falls back to storing plaintext if Keystore encryption
is unavailable. Do not assume every saved secret or chat/history file is separately encrypted in addition to
Android's device protection. History retention depends on
your settings. Reports are stored in app-private `noBackupFilesDir/ai-reports`, excluded from Android backup,
until you delete them or clear the app's data/uninstall it. At most 100 reports can be saved; the app asks you
to delete reports when full instead of silently deleting them.

You can delete history/threads and memory using their in-app controls, delete saved reports from their menu,
or remove all local Backstage data through Android app settings. Settings/skills exports and shared files are
copies you control; delete those separately. Backstage's settings export excludes chats, task history and AI
reports. Platform backup or device transfer of other app data depends on the shipped manifest and Android
settings; reports use the explicitly excluded directory. Data already sent to a provider, MCP peer, mail
recipient or another app is subject to that recipient's retention and deletion procedures.

HTTPS provider connections encrypt data in transit. Custom endpoints, local Ollama and the built-in MCP HTTP
server can use unencrypted HTTP; do not assume all connections are encrypted. Use trusted networks or a
protected tunnel and never expose the MCP server publicly without appropriate transport protection.

## Contact, children and policy changes

Backstage is a general productivity app and is not designed specifically for children. Do not submit other people's private data without
appropriate permission. Contact the publisher through the project repository for privacy/deletion requests; use provider support for provider-held data. Changes to data practices require
an updated policy, disclosures and, where applicable, renewed consent.
