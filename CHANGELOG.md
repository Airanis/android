# Changelog: the Android app

The server's changes are in [harness](https://github.com/Airanis/harness/blob/main/CHANGELOG.md), the web and computer
app's in [web](https://github.com/Airanis/web/blob/main/CHANGELOG.md).

## Unreleased

- Shortcuts, in Settings: a `/name` of your own stands for a longer text, a command with its options or an ordinary request
  (`/mini the news` for `Summarize in three points: the news`); `{text}` says where what you write goes. The same on all your devices.

## 0.5.0

"Server 0.4" marks what needs version 0.4 of the server. Everything else goes on working with a 0.3 server.

### Languages, accessibility, camera and screen
- Attaching from the library: the server's collections (albums, catalogues…) are there too, a tab each next to the documents, the
  creations and the vault; their pictures stay hidden until asked for.
- The server's tab of Settings: a row can be a menu (`"choice"`), to switch between what the server offers.
- A picture, full screen or waiting in the message: highlight a part of it with a finger (brush, eraser, undo, zoom), then say what
  should change there; the server's tools change only this part (server 0.4).
- The page of a thing of a catalogue: what you made with it, taken from your creations, comes last (server 0.4).
- A command names a picture of the creations by its reference (`#img-…`): it is the one changed, or what serves as a model ("the hat from
  #img-…"), as the sentence says; one not found is told, nothing is made without it (server 0.4).
- Pictures a tool shows in a grid: a long press on one, then a touch on others, to save them, send them to another app, put them in the
  vault or in a collection of the server.
- Message: what `#` and a word of the server list has a thumbnail each, and a line of help above when there is more to it; a short list shows
  before any letter (people to write to, voices, places…: the server says which).
- Message: after `#` and a word, the favourites that match come first; several things can be named in brackets, `[#word:a, #word:b]`.
- A creation, or a picture of a catalogue, full screen: a button at the top asks for it again in a new chat, its request written in the field.
- Pictures a tool made with only one setting changed (`series`) show as one, with a slider under it, and a button to keep the one shown.
- A picture of a catalogue's page, full screen: a button at the top shows the text that goes with it (what made it), to copy.
- Mini-apps: a button that asks for a file can take several at once (`"several": true`), such as the front and back of a bottle.
- Mini-apps: what a button started goes on when you leave the app, and its answer waits for you. A connection lost meanwhile no
  longer sends the request twice, and says that the server finishes by itself.
- Mini-apps: actions can be round buttons with their own icon, on a line of their own, under the search field.
- Message: `#` and the word of a tool server (its collections), then two letters, list its things to name in the message.
- Library: a button at the end of the tabs asks the server again for what the open tab shows.
- Library: what a catalogue's server is adding is followed in its tab, until it is there.
- Library: a catalogue whose server sorts it comes under titles, folded, each with how many it holds.
- German, Spanish and Italian, beside English and French: the screens, what the app tells the model, the phone's own model and
  its examples. Settings, Appearance: the language of the app (Android 13 and later; the phone's before).
- During a voice conversation, show the assistant the camera or the screen. Only the last few pictures go, with your words, to a
  model on this phone or on your server, never to a third party; a bar says so all along and stops it at once; nothing is kept.
- Gemma 4 E2B on the phone sees pictures (large download, 8 GB of memory). First version, tell us how it runs.
- Screen readers: each button says its name and what it is, titles are titles, switches are read with their label. Small buttons
  answer to a finger over 48 dp, colours are contrasted enough, the captions of a voice conversation are whole.

### Conversations
- Fixed: a new chat was kept only once its first answer had ended; the app closed by Android before that lost it. The
  question is now kept as soon as it is sent, and the answer, which the server finishes by itself, is read when the chat
  opens again.
- Fixed: opening another chat during an answer wrote that answer into the chat opened.
- Fixed: the vault code and a server's token showed in clear while typed.
- The app closed by Android in the background opens again on the chat that was there.

### Getting started
- First launch: on this phone, with an API key, or with a server. The app proposes the model this phone holds well, or
  checks the key and lets you choose among the provider's models, before the first message.
- With a server whose sign-in provider speaks SCIM 2.0: Settings, People, invite someone makes their account, as an adult or a
  child, and can take it back (server 0.4).
- With a server: Settings, Invite a device shows a QR code that leads another phone to it. It holds the address only.

### Look
- Questions, forms and short messages have the look of the rest of the app, dark and light; a question that erases something
  says so.

### Your data
- With a server whose tools keep collections of pictures (a trainer's datasets, albums…): one more tab in the library. Any
  picture can be added to one, from the viewer or a selection; each has a caption, by hand or by the model; the server's
  own buttons and work in progress show there.
- The pictures of a collection stay hidden until the eye is touched; a touch on one opens that one alone.
- Closed collections open from their screen, with the passphrase their server asks for, then with the fingerprint.
- Collections a server fills itself (a catalogue) open on the first one, the others a touch away; a touch on a picture opens its
  page: text, link, other pictures.
- With a server: Settings, Backup makes one encrypted file of your whole account (chats, projects, tasks, notes, files,
  memories, vault) and restores what is missing from it. (Server 0.4.)
- Sealed things: a conversation, a note, a document or something to remember, encrypted on the phone with a key the server
  does not have. The assistant cannot read them any more; undo it to use them again (server 0.4).
- Notifications: what this phone and your other devices are told, by kind, with or without the content (server 0.4).

### Assistants and services
- Assistants: instructions, tools and ideas to start with, for one kind of help. Start a chat with one, share it with
  people of the server, or send it as a file; what it is told can always be read first. An assistant can have its own
  memory and documents, apart from your other chats.
- Connections: a list of known services to connect to (Notion, Todoist, Jira, GitLab, Kiwi.com…), beside any other by its
  address. GitHub, with a key you make there.

### This server
- Settings, This server: its state (services, disk, last backup, HTTPS certificates, new versions) and what to do when
  something is wrong. (Server 0.4.)
- Back up and update the server from there, once `airanis.sh care on` was run on the machine; administrators are told when
  something is wrong (server 0.4).

### Files and pictures
- A picture, a video or a document opened from a conversation: swipe for those before and after it, sent or made. The
  same in the library, the creations and the vault. Videos and documents open in the app.
- Library, creations and vault: a long press chooses a file, then others, to attach them to a chat, send them to another
  app, save them, put them in the vault or delete them.
- Creations of the tools the server calls discreet are hidden until asked for (server 0.4).

## 0.4.0

"Server 0.3" marks what needs version 0.3 of the server. Everything else of the app goes on working with a 0.2 server.

### Conversations
- Import from ChatGPT and Claude: the file they give with your data, read on the phone.
- "Continue in a new conversation from here", from a long press on a message; the first conversation stays as it was.

### Tools and services
- "/" lists the server's tools and runs one at once, without the model (server 0.3).
- Connections: outside services (MCP servers) you add for yourself, with a key or a sign-in in the browser. With a server
  (0.3, when its administrator turned it on) or without one.
- Without a server: the assistant can write and run code for exact calculations and your files, apart from the app and
  without network.
- Without a server: the phone's own calendars, once you allow it; read only.
- Without a server: mini-apps imported from a file.

### Files and pictures
- Library, creations and vault as thumbnails or as a list.
- Attach a file of the library, the creations or the vault to a message.
- A picture opens in the app, to zoom, instead of the phone's gallery.

### For administrators (server 0.3)
- Settings › This server: the models and their download, who may use each tool, MCP servers for everyone, limits.
- Settings › People: cut someone's access at once on all their devices, and give it back.

### Privacy and security
- What the anonymizer hid is not sent to an outside service unless you allow it for that service; each call is in the
  list of what was sent.
- GitHub looks for secrets in every commit.

## 0.3.1 and before

See the [releases](https://github.com/Airanis/android/releases).
