# Airanis Android

An Android app for an Airanis server, and the library to build your own.

- **`core`** (`org.airanis.core`): sign-in with OpenID Connect (Authelia, Keycloak, authentik…), the chat with the
  Airanis harness through the gateway (streamed answers, images, tools, memory), conversations kept on the phone and
  synchronised with Airanis Store, the mini-app grid behind the logo, settings, and a small UI kit (`Ui`) so every
  screen and mini-app looks alike. English and French.
- **`app`**: a ready-to-use app built on `core`, branded without touching code.

Apache-2.0. Part of [Airanis](https://github.com/airanis).
What comes next: the [roadmap](https://github.com/Airanis/harness/blob/main/ROADMAP.md).

## Make it yours

1. Copy `airanis.properties.example` to `airanis.properties` and set:
   - `app.id`, `app.name`, `app.welcome` (and `app.welcome.fr`, `app.name.fr`…: per language);
   - `gateway.url`: your [Airanis Gateway](https://github.com/airanis/gateway);
   - `oidc.issuer`, `oidc.client_id`, `oidc.redirect_scheme`: the app's client at your provider, with the redirect
     URI `<redirect_scheme>://oauth2redirect` and the scopes `openid profile email groups offline_access`.

   Or leave `gateway.url` empty for a **generic app**, one APK for any installation: at the first launch it asks for
   the server's address (typed or scanned as a QR code), reads only how to sign in (`GET /app/sign-in`, public,
   off until the installation sets `[app] generic = true`), then, signed in, the rest of the gateway's `[app]` table
   (`GET /app/config`); Settings › About › Server changes it, erasing what the app kept. Each installation then
   allows `<redirect_scheme>://oauth2redirect` for its client. The same screen offers **Without a server**: local
   mode, where the chats, the assistant (its harness) and its memory live on the phone, with a third-party API
   (anonymized on the phone first) or the phone's own model. `airanis-generic.properties` is the published app
   (`org.airanis.app`), built by `tools/build-generic.sh`.
2. Put your images in `branding/` (see `branding/README.md`): `logo.png` for the home page and the drawer,
   `icon.png` for the launcher (the logo is used when there is none).
3. Colors: override the `airanis_*` colors, and `airanis_light_*` for the light theme (`core/src/main/res/values/colors.xml`), in `app/src/main/res/values/`.
4. Build: `bash gradlew :app:assembleDebug` (set `AIRANIS_DEBUG_KEYSTORE` to keep the same signing key between
   builds, so updates install over the previous version).

## What the chat does

- Streamed answers in Markdown; stop at any time. A long press on a message: copy (all or a selected part), answer again, or edit and resend.
- **The "+" menu** of the composer: attach photos or files (text files as text, a PDF as images of its first pages),
  deep thinking, the tool groups offered by the server, a temporary chat (never saved, nothing remembered).
- **The "⋯" menu** of the top bar: new chat, temporary chat, rename, delete.
- **The app of a chat**: a page the assistant makes in a chat (a list to tick, a small game…) opens from a button at the
  top right, which offers to make one when there is none; what is done in it is kept, offline too. Shared with the chat,
  its data are each person's own or common to all, as the chat's owner chooses in "Share with…". `tools/e2e/page.py`
  checks such a page in an emulator: the unit tests have no WebView.
- **The drawer**: new chat and the conversations, synchronised with the store (offline first, newest copy wins);
  at the bottom, Settings and the account.
- **Settings**, in tabs. General: personal instructions, the model and how it answers (precise, balanced,
  creative; deep thinking), default tools, memory, the account, about. Mini-apps: which ones the grid shows.
  An app adds its own groups by subclassing `SettingsActivity` (`extraGroups`).
- **Mini-apps**: touch the logo and the home page flips to the grid. The grid shows the native mini-apps your app
  registers, and from the store's catalog: web mini-apps (`config.url`) and mini-apps described without code
  (`config.blocks`, see "Describe a mini-app"). When the store has a catalog,
  it decides which mini-apps each person may see (profiles, groups, the administrator's choices).

## Menus

What the menus hold is in a file, not in the code: `core/src/main/assets/airanis/menus.json` is the default; put
your own in `branding/menus.json` (checked when building) to replace it. It lists:

- `top_bar` (two buttons at most), `drawer.sections` (rows under the search field, in sections with an optional
  `title`), `drawer.footer` (icons at the bottom);
- `composer` (the "+" menu), `conversation` (the "⋯" menu), `message` (long press on a message): sections with a
  `title` and `items`;
- `settings.tabs`: the tabs of Settings and, in each, its groups in order: `personalisation`, `models`, `tools`,
  `chat`, `appearance` (dark or light theme, coloured icons), `messages`, `notifications`, `app` (your app's groups, from `extraGroups`), `import` (conversations from ChatGPT or Claude), `account`, `about`; the tab `miniapps` is the mini-app list, `people` (administrators only) the people, their devices, the groups to share with, and cutting someone's access, `installation` (administrators only) the server's models, who may use each tool, and the limits.

An item is `{"action": …}` with, optionally, `label`, `icon` and `profiles` (e.g. `["admin"]`). Built-in actions:
`photos`, `files`, `from_library` and `from_vault` (one of the person's own files, attached to the message), `think`, `tools`, `temporary`, `chat_app` (the app attached to the open chat, or the offer to make one; it takes the place of `temporary` in a chat), `erase`, `new_chat`, `conversation_menu`, `rename`, `delete`, `copy`, `select_text`,
`regenerate`, `edit`, `settings`, `account`, `mini_apps`, `check_updates`, `projects`, `library`,
`add_to_library`, `memory`, `email`, `search`, `tasks`, `calendar`, `notes`, `pin`, `archive` (the open conversation),
`archives`, `artifacts` (pages and small apps the assistant made: changed with it, published when the server allows it), `jobs` (work in progress), `scheduled` (scheduled tasks), `reminders`, `move` (the open conversation to a
project), `to_project` (a project made of it), `share_conversation` (with people of the server), `assistant` (voice assistant), `interpreter` (spoken translation between two people),
`who_answers` (the phone's model, the server or an API), `pin_message` (message menu), `pinned_messages`, `action` (action mode, in the "+" menu), `actions`, `help`.
Titled sections of the drawer fold, folded by default (the choice is remembered).

A long press on an entry of the drawer pins it under the message field of the home page (4 at most); the pins
are kept in the store (kind `preference`, id `home_pins`), so every phone of the account shows the same. Generic actions add entries without code:
`prompt` (`text` goes into the composer; with `"send": true` it is sent), `miniapp` (`target`: a mini-app id),
`url` (`target`: a web address). A label is a string resource (`"@airanis_photos"`), text, or one text per
language (`{"en": "Summarise", "fr": "Résumer"}`); an icon is a drawable name (`"image"`, `"airanis_ic_image"`,
or one of your app's).

## Conversations, work in progress, scheduled tasks

A long press on a conversation of the drawer pins it (shown first) or archives it (out of the drawer, in
Archives, still found by the search); both are fields of the "conversation" document, the same on every phone.
Work in progress lists what the harness is doing for the account (`GET <harness>/jobs`): every tool call and the
long jobs of MCP servers, with their progress, even when the chat is closed. Scheduled tasks are instructions the
harness carries out on its own (once, every day, every week; "scheduled_task" documents), each run written in a
conversation.

## Import, and outside services
- **Import** (Settings): the zip ChatGPT or Claude gives with one's data, or its `conversations.json`, read on the phone
  one conversation at a time (`ConversationImport`). Dates, archives, texts of attached documents are kept; pictures are
  named only. Importing the same file again adds what is new and never replaces a conversation.
- **Connections** (Settings › Tools, when the harness has `[connections]` on): MCP servers a person adds for themselves,
  with a key or by signing in to the service in the browser (`ConnectionsPanel`). Without a server the phone calls them itself (`McpClient`).

## Continue from a message
A long press on a message, "Continue in a new conversation from here": a copy up to that message goes on by itself, the
first conversation stays as it was, and the new one links to it. A copy of a shared conversation is private.

## Export, code canvas, work document

- **Export** (conversation menu): the conversation as Markdown or as an A4 PDF, through the share sheet; pictures and
  attachments are named, not included.
- **Open the code** (message menu, on answers with a fenced block): the block full screen, editable; *Back to the chat*
  puts it, changed, in the message field. Nothing is kept on the server.
- **Work document** (a project's screen): the Markdown document the assistant keeps for the project (harness
  `builtin.workdoc`, offered by itself in the project's conversations: the app sends the conversation's project);
  read it, edit it, share it, and restore an earlier version from History.

## Actions on the phone

The harness group `phone` (builtin) asks the app to act: open an app by its name, a timer in the clock, the
flashlight, the volume, a call or a text made ready (the person presses call or send), directions in the maps app
chosen on the phone, a settings panel (Android lets no app switch Wi-Fi or Bluetooth itself), the camera. The app
runs them as they come (`DeviceActions`), from the chat, the voice assistant and the quick capture. A contact's
number is looked up on the phone (contacts permission asked the first time), never sent. Children: timer,
flashlight and volume only.

## Children and parental control

Accounts in the gateway's `child_groups` have the **child** profile; the server decides what it opens to them (the
harness tool groups and the gateway's `child_allow` routes, the store's mini-apps per profile). The app adds:

- **shorter menus**: entries of `menus.json` with `"profiles": ["admin", "user"]` are left out for children (temporary
  chats, memory, email, scheduled tasks, actions, research, tools, action mode, vault, Send to);
- **a parent code** (Settings › Parental control, on the child's phone): kept on the phone as a salted hash, asked
  before Settings open, which then stay open 10 minutes (or *Lock now*);
- **who sees each mini-app** (administrators, Settings › Mini-apps): profile by profile, for everyone, kept by the store;
  a profile the mini-app's description locks out stays greyed.

## Moving conversations, projects

A long press on a conversation (drawer, project, archives), or the "⋯" menu of the open one: pin, **move to a
project** (or out of any), **make a project of it** (a new project holding it, then its settings to write its
instructions), rename, archive, delete. A long press on a project, or its "⋯" menu: settings, a sub-project, **move
under** another project, **add conversations** (ticked in a list), pin, archive, delete (its conversations kept out of
any project, or deleted with it; its sub-projects move up).

## Commands

"/" and the first letters list the server's tools (`GET /commands` of the harness); the one chosen runs at once, without the model, on
the text written, `option=value` and the file attached, else the latest one of the conversation that suits (`Commands.kt`).

**Shortcuts** (Settings, Chat; not for a child): a `/name` of your own stands for a longer text, a command with its options or an
ordinary request; `{text}` says where what you write goes, else it goes at the end. The app writes it out before sending; kept in the
store (kind `preference`), the same in the web app (`Shortcuts.kt`).

## Sharing between people, mentions

**Share with…** in a conversation's or a project's menu: people and groups of the server, one switch each (those the
person may write to; a child's rules are the same as for messages). Everyone reads and writes; a shared conversation on
screen follows what the others write within seconds, and two people writing at once lose nothing. What others share is
under "Shared with me" (drawer, Projects). Its owner alone renames, moves, archives or deletes it.

`@` suggests the people of the conversation, then the others the person may write to and their groups (by the beginning
of any of their names, accents or not). Naming someone who is not in it yet shares it with them: said above the field in
a new chat, asked first in one already begun. Only in one's own plain conversations. Whoever is named is notified. A message that starts with `@Name` is for that
person: the assistant does not answer it. The assistant answers with the tools of whoever asks. A shared conversation
never uses a personal memory (a project keeps its own, for its owner), and results shown in it cannot open pages or menus
that call tools. Pictures attached on a phone stay on that phone: the others see the message without them.

`tools/e2e/sharing.sh` plays all this on the app's screens against the real store, without an emulator.

## Sharing from other apps

The app is in Android's Share menu: a text, a link, photos or files (10 at most) go, as the person chooses, to a new
chat (in a project or not), an existing conversation (attached to the message field, not sent), the library (a
project's or the general one) or the tasks.

## Reminders, notifications, offline

- **Reminders** ("reminder" documents; the harness extension `reminders` lets the assistant set them): the phone sets
  an Android alarm for each, so it rings on time even offline; an **alarm** rings until stopped (full screen over the
  lock screen, Stop, Snooze 10 min), a plain reminder is a notification. Screen: action `reminders`. Alarms are set
  again after a restart or a change of time zone.
- **Notifications**: instant through **UnifiedPush** (a distributor app such as ntfy, no Google service) when the store
  has VAPID keys; otherwise a background sync (every 15 minutes, WorkManager) shows the same ones: work of the
  harness done (scheduled tasks, actions, a confirmation awaited), messages, mentions. Settings › General ›
  Notifications. Or **Firebase**, with no app to install: put the Firebase project's `google-services.json` in
  `branding/` (or `fcm.google_services=<file>` in airanis.properties) and the service account in the store
  (`[push] fcm_service_account`). The build then adds the `fcm` module (without that file the app holds no Google
  code); Google only carries a type and an identifier, the phone fetches the rest from the store.
- **Each device**: Settings lists the person's devices and what each is told (messages, mentions, finished work, the server's
  state), with or without its content. The store applies it before sending; the phone too, to what it finds by itself.
- **Offline**: a message written without a network waits in its conversation ("Waiting for the network") and is sent
  when the network is back, the answer written in the conversation and notified; a quick capture likewise. Tasks,
  events, projects and reminders changed offline reach the store at the next sync.

## Sealed things

Library › Sealed: a conversation (its menu), a note, a document or something to remember, encrypted on the phone with a key
the server never has (`Seal.kt`, same format as the web app's; written down in the store's README). The key opens with a
passphrase, kept on the phone by Android's keystore if asked, or with a recovery key shown once. The assistant can no longer
read what is sealed, unless it is attached to a chat, or a memory is joined to the messages. Pictures and sounds that were
only on the phone are sealed too; if it is undone, they come back among the creations. Not offered without a server, nor to a
child's account.

## Sounds and videos for the tools

A sound or a video attached in the chat (+ › Files; 20 MB at most) goes whole to the tools that take files (an audio
server: transcription, editing…), and stays with the conversation, like the sounds the tools make: "now cut the
end" works on the last one. A sound a tool made plays under its answer (touch to play or stop, long press to open
it in another app).

## Without a server

Everything stays on the phone (`Local*.kt`), with a third-party API or the phone's own model:

- the memory, tasks, notes, calendar and reminders, read and written by the assistant; projects and their work document;
- the library: the documents' files and their text, searched and read by the assistant;
- pages, checklists and the app of a chat; the interpreter and the voice assistant (with the phone's own voices);
- scheduled tasks, carried out at their time by the phone, even asleep (Android may delay them to save the battery);
  the answer comes as a notification. Nothing acts on the phone while nobody is there;
- web search, pages, Wikipedia and the weather, asked by the phone itself (Settings › Tools turns them off);
- outside services (MCP servers over streamable HTTP), added in Settings › Tools › Connections with a key or a sign-in in
  the browser (OAuth with PKCE; the browser comes back to `http://127.0.0.1:47813/connected`, on the phone only). Keys are
  sealed on the phone. What the anonymizer hid is refused to them, unless the person allows it for that service; each call
  is in the list of what was sent. At most 20 services, 60 tools each; `https://`, or `http://` on the home network;
- code: the assistant writes JavaScript for exact calculations or to go through the conversation's files, a hidden page runs
  it (`RunCode`, `assets/airanis/run.html`, the web app's file): no network, nothing of the app, ten seconds;
- the phone's own calendars (Google, Samsung…), once the person allows it and chooses which: shown with the app's events,
  read by the assistant, never changed nor copied (`PhoneCalendar`);
- mini-apps from a file (`LocalMiniApps`, see "Mini-apps from a file").

Outside services and code go with a third-party API: the phone's own small model does without them.

- archives, pinned messages, and a vault kept on the phone (`LocalVault`): files encrypted, opened by a code or by the
  recovery key shown once.

Without a third-party API and with the web off, nothing leaves the phone.

Settings › Back up everything writes chats, memory, tasks, notes, documents, vault and settings into one file encrypted
with a password (`Backup`: AES-256-GCM, key by PBKDF2), wherever Android's file picker can put it; Restore a backup
replaces what the phone holds with it, all or nothing. The API key, the model, the outside services with
their keys and the choice of phone calendars are not in it. Without the password the
file cannot be read.

## Home screen widgets

"Make me a widget with my tasks and the weather in Quimper": the assistant describes it with ready-made blocks (text,
tasks, calendar, reminders, a note, weather, a countdown, buttons), the app checks the description and draws it, no
code is ever run (`HomeWidgets.kt`; the tool is the harness's `phone` extension, or the phone's own without a server).
Android asks where to put it. A task is ticked from the widget, a button opens the chat with a sentence ready. Asking
for a change replaces the widget of the same title; Data › Home screen widgets lists them. Updated when what it shows
changes, and each hour; the last forecast is kept offline. The weather is asked by the phone to Open-Meteo. What a
widget shows is seen by anyone who sees the screen: nothing of the vault, the messages or the memory can go in one.

## The phone's own model

Settings › Model on the phone downloads, once, the language model the gateway offers as `phone-llm` (`[updates]
models`, a MediaPipe `.task` file such as Gemma 3n E4B, about 4 GB) with Android's download manager. The chat then
answers on the phone when there is no network (or always, or never: Settings), text only; with a server, without
tools, web or memory. Without a server it uses the phone's tools like a third-party API does, except writing whole
pages; Settings › Model (also "Who answers" in the "+" of the chat)
chooses the phone, the server or a third-party API, with the phone taking over without a network, and deletes nothing. MediaPipe has no tool calls, so they are written in the text (`ToolText`), and only the tools that the person's words
point to are shown, with examples (`PhoneTools`, French and English); a small model still gets some of them wrong. Such answers are marked "Answered on the phone". GPU when the phone allows it, else CPU; arm64 phones.
`LocalModel` in core.

Settings lists models that download without an account, beside the one the server offers if it does (the only one shown to a child), their SHA-256 checked, on Wi-Fi
(or with mobile data, never roaming, once the person has agreed to it): Qwen 2.5 1.5B
(1.6 GB) and Phi-4 mini (3.9 GB). Several can be kept: a touch chooses the
one that answers, only one is in memory, given back three minutes after the last answer. Gemma asks for a Hugging Face account: its page opens, and the file is imported.

## Anonymizer

`org.airanis.core.anonymize` hides personal data before a request goes to a third-party model, as the harness does
(same `rules.json`, prompt and test corpus, copied by `tools/sync-anonymize.sh`): fixed rules, the names you list,
then GLiNER (`phone-ner` in `[updates] models`, ~300 MB, downloaded from Settings › Model on the phone, or without a server from this repository's `name-finder-1` release; build it
with `tools/gliner-quantize.py`), then the phone's language model. Fails closed: nothing is sent when it cannot run.
Local mode uses it for every message sent to a third-party API.

## Connectors: printer, other devices, shared screen, yours

"Send to…" on an answer (and the assistant's `send_to` tool) lists where things can go: the server's printer, the
other devices of the account (as a notification, full screen, or read aloud) and the connectors their apps
registered. Settings › This device: its name, whether it receives, and "Shared screen" (a tablet on the wall, a
TV: what is sent to show opens at once, over the lock screen, in large type). Received items stay in This device ›
Received.

A connector of your own (a USB MIDI pedal, an audio interface, a label printer…), in your Application.onCreate:

```kotlin
Connectors.register(object : Connector {
    override val id = "looper"
    override val label = "Looper pedal"
    override val accepts = listOf("text")
    override fun available(c: Context) = myPedal(c) != null      // shown "Not connected" otherwise
    override fun send(c: Context, d: Delivery): String = myPedal(c)!!.load(d.text)   // blocking; a short report
})
```

The device declares it to the store; the assistant and the other devices see "Looper pedal (Studio phone)".

## Captures (library)

The library's **Captures** tab records with the microphone (in the foreground: the screen may be locked; stop from
the app or the notification), imports an audio file or the sound of a video, and keeps each capture in the store
(kind `capture`, the sound as an attachment). The server transcribes it (harness `[voice]`), the assistant summarises
it; then: talk about it in a chat, add the transcript to the library, share it, put it in the vault.

The **Creations** tab holds the files the tools made (pictures, documents, sounds) and the artifacts. A long press on
a creation offers **Redo** (from the recipe the harness kept): run the tool again as it was, or ask again in a new or
temporary chat, the request written in the field to change.

## Chat details

- A **microphone** in the message field writes what is said (the assistant's recognizer: the phone's or the server's).
- Long press on a message: **Share** (any app) and **Send to the vault** (a Markdown file), besides copy, read aloud…
- The top bar holds the temporary chat, **messages** and the voice assistant; neither is in the drawer any more.
- A **flame** at the top right, once a chat has messages, erases it completely: a temporary chat at once (a fresh one
  follows); a kept one after a confirmation, here, on the server and the other devices, with its files and what the
  memories drew from it (`DELETE /memories/<name>/conversations/<id>` of the memory service).

## Barcodes and photos asked by a tool

A tool may need something from the phone (harness `ask` event, `McpService.ask` on the server side): after the
answer, the app opens its **barcode scanner** (ZXing, no Google services) or the camera, and sends the code or the
photo as the next message; from the voice assistant, a scanned code is sent like a spoken sentence and a photo opens
the chat. The "+" menu of the message field also has "Scan a barcode" (action `scan`), which writes the code in the
field.

## Indicators, shared memories

- **Context**: above the message field, once the model's context is half full, "Context 62 % full", and when the
  harness summarised older messages for the answer, how many (tap for details). From the harness's last event.
- **Sync** (Settings › General › Indicators): changes waiting to be sent, messages waiting for the network, the last
  sync or its error; "Sync now".
- **Usage** (Settings › Usage, the `usage` tab of `menus.json`; without it, a row of Indicators): over 24 h, 7, 30 or
  90 days (harness `/usage`). Summary: tokens, the model's time, time to the first word, answers; by day, model,
  project and origin. Tools: calls, failures, mean and 95th-percentile time, last use of each tool, and the groups
  never called. Mini-apps: answers and tool calls of each (a mini-app's blocks send `source: "miniapp:<id>"`).
  Accounts, for administrators. Counts only, never what was said.
- **Shared memories**: when the gateway gives the person's groups a memory (`[memory] shared_groups`), the chat reads
  it with theirs and writes to it when asked to remember something "for everyone"; one switch per group in
  Settings › General › Chat.

## The phone's assistant

Chosen in Android's settings (Default apps › Digital assistant app), the app's voice assistant opens with a long press
on the power or home button. Android then uses the app's speech recognition service for the other apps too: it hands
each request to the phone's other recognizer, or to the server when the assistant's recognition is set to the server.
Nothing of the screen is read.

## Home page, top bar, assistant settings

An entry pinned to the home page (long press on it in the drawer) shows under the message bar and leaves the
drawer; a long press on it there unpins it, and it is back in the drawer. The top bar's actions (up to four,
`top_bar` in menus.json) are by default: temporary chat (a second touch leaves it; in a chat, its app), voice assistant and
the flame (`erase`, shown only when the chat has messages). The
app's name at the top of the drawer goes back to the home page; Recents folds like the other sections; a small
microphone marks the conversations held with the voice assistant. Photos: Android's own choice between the camera
and the pickers (gallery, files). Tasks have a category (one in use or a new one) and a description.

Settings › Assistant tab: name, wake word, engines, voice and rate on this phone; for
administrators, the personalities (`GET/PUT <harness>/assistant/config`): a name, a voice and instructions for
everyone, then for people chosen as pills (persons, groups, profiles).

## Action mode, pinned messages, help

"+" › Action mode turns the next message into an objective the assistant reaches on its own (harness extension
`airanis_harness.builtin.agent`): it plans steps, runs them with the person's tools, and stops before anything that
commits them (sending, deleting, buying…) until they confirm it on the task's screen; the report ends in a
conversation. Actions lists them; they also appear in Work in progress.

A long press on a message pins it; Pinned messages (drawer) lists them across conversations.

Help (bottom of the drawer) shows a few basics, then one section per tool group the server offers this person, with
sentences to try (`GET <harness>/help`): a server added later appears by itself. A touch puts the sentence in a new
chat, a long press in a temporary one.

## Voice assistant

The button at the top right of the chat (menus.json `top_bar`) opens the voice assistant: it listens, answers aloud and listens again, the
exchange being an ordinary conversation. Settings › Voice assistant: its name, which is also the wake word (when
"Wait for the wake word" is on, only what starts with the name is taken, then follow-ups for a few seconds), and
for speech recognition and synthesis the phone's engines or the server's (`[voice]` of the harness), with the
voice and the speaking rate. The wake word is heard by the assistant's screen while it is open; there is no
listening in the background. Speaking while the assistant talks stops it and listens (Assistant › "Interrupt by
voice", on by default; the phone's echo cancellation and a measure of the speech's own echo keep it from hearing
itself).

## Updates from within the app

When the gateway publishes an APK (`[updates] android_apk` in gateway.toml), the app checks for a newer version
when it comes to the foreground (at most every 4 hours, or Settings › Check for updates), downloads it, checks its
SHA-256 and opens Android's install screen. Raise `app.version_code` in airanis.properties for every release.

The published app without a server can look for a newer version on GitHub (`updates.github`): when the person touches
Settings › About › Check for updates, or once a week if they turn that on (off by default). GitHub sees the phone's IP
address; the versions are compared on the phone and the request is listed with what left it. A mark beside the version
opens the release's page; nothing is downloaded. With a server the phone never asks GitHub: the gateway does, if its
administrator set `[updates] check_releases`, and tells administrators only.

## Write a mini-app

```kotlin
Airanis.register(MiniApp("recipes", getString(R.string.recipes_title), R.drawable.my_icon) { activity ->
    activity.startActivity(Intent(activity, RecipesActivity::class.java))
})
```

Airanis brings its own mini-apps, registered by `Airanis.init` (the interpreter, id `interpreter`); take one out
with `Airanis.unregister(id)`.

Use `Ui` for the screen (`Ui.scrollScreen`, `Ui.topBar`, `Ui.group`, `Ui.listRow`, `Ui.button`…) and `StoreApi`
for its data (`list`, `put`, `delete`, with an optional shared space); see `core/.../ui/NotesScreens.kt`, the built-in notes, for a screen kept offline with `EntityStore`.

## Describe a mini-app (no code)

A catalog entry whose `config` has `blocks` opens as a screen of widgets: each block is filled by one tool called
directly (`POST /tool_call`), or by one question to the model answering as a widget (`POST /ask`), kept on the phone
and refreshed on demand (the button at the top, or each block's own).

```json
{"id": "elections", "label": "Elections", "config": {
  "iconPath": "M3,10L21,10L21,21L3,21Z",          // its icon: SVG path data on a 24×24 grid (even-odd fill)
  "intro": "One line under the title.",
  "tools": ["polls", "news"],                     // tool groups of the "ask" blocks
  "questions": ["Who leads the polls?"],          // chips that start a chat
  "blocks": [
    {"id": "polls", "title": "Polls", "tool": "polls.first_round", "args": {"months": 6}, "refresh": "hourly"},
    {"id": "week", "title": "This week", "ask": "Sum up the week in 5 points.", "widget": "markdown", "refresh": "daily"}
  ]}}
```

`refresh`: `open` (each time), `hourly`, `daily` (the default of questions) or `manual`. A tool's widgets are shown as
they come (a tool may give several: figures and a chart); a question's answer is the widget asked (`markdown`,
`list`, `table`, `chart`, `stats`, `map`, `gallery`), or text when the model's JSON cannot be read. A failed refresh
keeps the last result. Charts: touch a name of the legend to show only that series (several may be chosen), pinch to
narrow or widen the time window and move it with a finger, double tap or "Show all" to undo; a chart with `"views": [{"label", "labels", "series"}]`
shows chips that switch between views of the same data (`"view"`: the one shown first). A question shows only its answer, unless `"toolWidgets": true` (then also the widgets of
the tools the model used). Native mini-apps stay visible only if the catalog lists them too.

- **Search**: a tool block with `"search": {"param": "query", "hint": "Title, author…"}` shows a field; what is typed
  goes to the tool as `param` (the last search is kept). It waits for something to look for.
- **Pages**: a `list` or `gallery` item with `"open": {"title", "tool", "args"}` (or `"blocks"`, as a mini-app's) opens
  a page drawn the same way: a book's details, a dive with its profile, a chapter. A page may carry its own `chat`.
- **Talk about it**: `"chat": {"title", "context", "tools", "label"}` adds a button that starts a chat keeping these
  instructions and tool groups (the question chips start it too). On a page, the page's `context` is added to the
  mini-app's, so the chat knows the book or the dive shown.
- **On the device**: a block `{"id", "title", "local": {"type": "metronome" | "tuner" | "recorder", "data": {…}}}` is
  drawn by the app without calling anything (no refresh): a metronome, a tuner, a recorder whose takes go to tools.
- **Actions**: `"actions": [{"label", "tool", "args", "fields": [{"param", "label", "hint", "lines", "choices"}],
  "file": "mime types"}]` (on the mini-app or a page) ask what the tool needs, then call it; a choice is a string or
  `{"label", "value"}` (any JSON value); `file` asks for a file, sent as the tool's `files` (`"several": true`: up to 5).
  `"iconPath"` (24×24 path) draws a round button instead of its label, `"row": "Add"` puts those buttons on one line after that
  word, `"under": "<block id>"` places the action under that block's search field.
- `markdown` may have an `image` (shown above the text, a cover); a `chart` may be `invert`ed (a depth). URLs starting
  with `/` are gateway paths, loaded with the person's sign-in.

### Mini-apps from a file

Without a server, Mini-apps › Import a mini-app takes a `.json` (a catalog entry as above, or a list of them) or a `.html`
page, 2 MB at most. The app says what the file uses before keeping anything; a long press shares or deletes it.

- A block's `tool` is one of the phone's (`tasks.tasks_list`, `calendar.calendar_list`, `notes.notes_search`, `web.weather`,
  `web.wikipedia`…: only the name after the dot counts) or an outside service's (`<its name>.<tool>`). By itself a block only
  reads (an outside tool must say so: `readOnlyHint`); `task_add`, `task_done`, `note_write`, `event_add`, `reminder_add` and
  the other outside tools run from an action the person touches.
- A question (`ask`) is answered as text, with the reading tools named in `tools`.
- `config.url` opens an `https://` site. `generate`, and `refresh: "night"` worked out in advance, need a server.
- A page runs as the assistant's own do: apart from the app, its state kept with `window.airanis.save(object)`.

## On a TV

The app installs on Google TV and Android TV as it is: it shows in the TV launcher (`LEANBACK_LAUNCHER`, a banner made
from the icon, or `branding/banner.*`), signs in with a code (no browser needed), and every screen is driven by the
remote (`Tv.kt`: the focused button has a ring and grows a little, something is focused when a screen opens, the
messages of a chat can be gone through one by one). The remote's voice or search button dictates in the message
field. Nothing changes on a phone.

## Screenshots without a phone

```bash
SHOTS_DIR=/tmp/shots bash gradlew :app:testDebugUnitTest --tests '*ShotTest*'
```

## Changelog

What changed in each version: [CHANGELOG.md](CHANGELOG.md).

## Disclaimer

Airanis is free software made by an individual, provided "as is", without warranty of any kind, as its
[license](LICENSE) states (sections 7 and 8). You run it, and you are responsible for how you use it.

- **An AI can be wrong.** Check important information, above all medical, legal or financial. Never rely on it in an
  emergency.
- **Third-party APIs.** With one, your messages go to that provider, under its terms and at your expense, with your own
  API key. Anonymization reduces what is sent; it is not infallible. The `child` profile is refused when the model is a
  third-party API.
- **Not affiliated.** Names such as Claude, Anthropic, OpenAI, Google or Android belong to their owners and are cited
  only to describe compatibility. Airanis is neither affiliated with nor endorsed by them.

Privacy: <https://airanis.org/legal.html#app-privacy>.

## License

Apache License 2.0, see `LICENSE` and `NOTICE` (fonts under the SIL Open Font License, in `licenses/`).
Copyright 2026 Vincent (airanis.org).
