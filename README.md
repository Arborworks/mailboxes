# Mailboxes (for Arbor)

Persistent messages for players, also to players who are offline, as an [Arbor](https://github.com/Arborworks/arbor)
mod for Minecraft 26.3. A port of the core of the Spigot plugin
[Dans-Plugins/Mailboxes](https://github.com/Dans-Plugins/Mailboxes). Nothing in the game files or the world save
is changed: mail lives in Arbor's side files (`arbor-data/mailboxes/`), so removing the mod leaves the world as it was.

![A chat notice in the game: New message from AliceBot. /mail list unread](docs/media/mail-notice.png)

## Commands

| Command | What it does |
|---|---|
| `/mail` (or `/mail inbox`) | Opens the mailbox screen on a client with Arbor 0.7.0 or newer: your messages (newest first, `[NEW]` for unread) with Read and Delete buttons, paging, and a New message form. Reading a message offers Reply, Delete and Back. Without Arbor on the client the game's own dialog screen is used instead (pick a message, Read, Reply, Delete, New message), see below. |
| `/mail dialog` | The same dialog form on any client, also one with Arbor. |
| `/mail help` | A few lines listing the commands. |
| `/mail send <player> <text>` | Sends a message. The recipient must have joined this server at least once (found through Arbor's user cache, case-insensitive). Quotes around the text are optional. |
| `/mail list [unread] [page]` | Lists your messages, newest first, 8 per page, with a preview. `[NEW]` marks unread ones. |
| `/mail unread [page]` | Shortcut for `/mail list unread`. |
| `/mail read <id>` | Shows the whole message and marks it read. |
| `/mail delete <id>` | Asks first, with a clickable **[Confirm]** (it runs `/mail delete <id> confirm`, valid for 30 seconds); the confirmed command deletes the message. `confirm` without a request does nothing. The `[Delete]` link under a read message runs `/mail delete <id>`, so it asks too. |

On join a player with unread mail is told how many (action bar plus a chat line with a clickable `[Open mailbox]`). A recipient who is online is told the same way at once. In chat, listed messages are clickable (read) and a read message shows `[Reply]` / `[Delete]`. The compose screen limits text to 256 characters (Arbor text field limit); `/mail send` allows `maxMessageLength`. Message ids are
per mailbox and never reused.

### Dialog forms on a vanilla client

A player whose client has no Arbor mod gets the mailbox as the game's own dialog screens (Arbor's `Player.showDialog`, Arbor
0.8.0 or later): the inbox with a message picker (the 12 newest messages), the message with Reply / Delete / Back (Delete
asks first: Delete it / Keep it), and a New message form with To and Message fields. Nothing is installed on the client and nothing is saved by the dialogs; mail still lives only in
`arbor-data/mailboxes/`. `scripts/run-mailboxes-test.sh` proves it with the scripted vanilla-protocol client: it reads the
dialog packet, answers it as the game does (a custom click action with the input values) and checks that the reply arrived.

The New message form on an unmodified 26.3 client:

![The game's own dialog screen titled New message, with a To field (a player who has joined), a Message field with a 0/500 counter, and Send and Cancel buttons](docs/media/mail-compose-dialog.png)

### In the game

Sending a message ("Sent to AliceBot."):

![/mail send AliceBot ... answered with Sent to AliceBot.](docs/media/mail-send.png)

An unknown recipient is refused, and nothing is stored:

![No player called Nobody has joined this server, so there is nobody to send to.](docs/media/mail-unknown-player.png)

`/mail list` shows the newest message first, `[NEW]` marks unread ones:

![/mail list: three messages from AliceBot, all marked [NEW]](docs/media/mail-list.png)

`/mail read <id>` shows the whole message with its date and marks it read:

![/mail read 1: Message #1 from AliceBot with its text](docs/media/mail-read.png)

`/mail list unread` then leaves the read message out:

![/mail list unread: only messages #3 and #2](docs/media/mail-list-unread.png)

`/mail delete <id>` asks, then `/mail delete <id> confirm` deletes:

![/mail delete 1 answered with Deleted message #1.](docs/media/mail-delete.png)

The screenshots come from a real 26.3 client; `scripts/doc-shots-steps.sh` takes them again.

### The mailbox screen

On a client with Arbor, `/mail` opens the mailbox. A new message is announced with a chat line and a clickable `[Open mailbox]`:

![The chat line "New message from AliceBot. [Open mailbox]" with AliceBot standing in front of the player](docs/media/mailbox-notice-clickable.png)

An empty mailbox says so and offers New message and Close:

![The Mailbox screen: "Your mailbox is empty." with the buttons New message and Close](docs/media/mailbox-empty.png)

With mail, the screen lists the messages newest first, `[NEW]` for unread ones, with a Read and a Delete button on each row (paging, 8 per page, when there are more). Delete asks first (Delete it / Keep it):

![The Mailbox screen: "3 messages, 3 unread. Page 1/1" and three [NEW] rows from AliceBot, each with Read and Delete, plus New message and Close](docs/media/mailbox-inbox.png)

Read shows the message with its sender and date, and offers Reply, Delete and Back:

![The message view: "From AliceBot, 2026-12-13 22:29 UTC", the text "Bring a pickaxe." and the buttons Reply, Delete and Back](docs/media/mailbox-read.png)

New message is the compose form: a player name (a player who has joined the server) and the text, up to 256 characters:

![The compose form: "Send a message to a player who has joined this server (online or not)." with a Player name field, a Message field, and Send and Back buttons](docs/media/mailbox-compose.png)

## Config (`config/mailboxes.properties`, written on first start)

| Key | Default | Meaning |
|---|---|---|
| `maxMessageLength` | 500 | Longest message, in characters. |
| `maxMessagesPerMailbox` | 100 | A full mailbox refuses new mail (nothing is dropped silently). |
| `preventSendingToSelf` | true | Refuse `/mail send` to yourself. |
| `unreadNoticeOnJoin` | true | The "you have N unread" line on join. |

## For other mods: the `MailboxesApi` service

```java
// descriptor: depends=mailboxes ; compile against mailboxes.jar
context.services().lookup(MailboxesApi.class).ifPresent(api -> {
    api.resolve("Steve").ifPresent(uuid -> api.send("MyMod", uuid, "Your quest is done"));
});
```

`send(label, uuid, text)` returns `DELIVERED`, `TEXT_EMPTY`, `TEXT_TOO_LONG` or `MAILBOX_FULL`; `resolve(name)` maps a
name to a known player's UUID; `unread(uuid)` counts unread messages. A blank label shows as "a mod". Call it on the
server thread.

## Data safety

Every write goes through Arbor's `DataStore` (write to a temporary file, atomic rename), one file per player and no
name index (older versions wrote `name.*` keys to the server file; they are ignored and left in place). Sending stores
the message and the mailbox's advanced id counter in one write, so a crash leaves the old mailbox or the new one: no gap
in the ids and no reused id. `scripts/run-mailboxes-test.sh` kills the server with `kill -9` right after a send and
checks the mail is still there; `scripts/run-mailboxes-crash-test.sh` kills it at several moments of a burst of sends,
reads and deletes, and `test/.../MailCrashTest.java` (run by `scripts/unit-test.sh`, no game needed) does the same for
every write of the store.

## Not ported yet

- Attachments (`-attach`: items sent with a message) and the `maxAttachmentStackSize` / `attachmentsEnabled` options
- Archive and unarchive (`/m archive`), `list archived`
- `/m config` and `/m stats`, welcome message and quotes options, usage reporting (deliberately not ported)
- Permission nodes (Arbor has operator levels only)
- Tab completion of message ids (player names for `/mail send` do complete, offline ones too)
- Importing data from the Spigot plugin (this starts with fresh data)
- Later: mail across a tenant's servers through dsh-link

## Arbor gaps found

- ~~No way to look up an offline player's name or UUID~~ Resolved in Arbor 0.4.0:
  `Server.playerId(name)` reads the game's user cache, so the mod no longer keeps its own name index. Mail still
  cannot go to a player who never joined.
- Resolved in Arbor 0.7.0: `/mail` now uses literal subcommands (`send`, `list`, `unread`, `read`, `delete`, `inbox`, `help`) that tab-complete.
- Resolved in Arbor 0.8.0: the recipient of `/mail send` tab-completes every player the server has seen, online or not
  (`suggests` and `Server.knownPlayerNames`); it is still typo-checked on send.
- Still open: the screen has no scrolling list widget on server screens, so the mailbox pages 8 messages at a time.

Requires Arbor 0.8.0 or newer.

## Build and check

```
JAVA_HOME=<jdk 25> [ARBOR_REPO=<arbor checkout>] ./check.sh
```

Builds `build/libs/mailboxes.jar` against an Arbor checkout, then runs a real 26.3 server (scratch world, loopback only,
port 25703 or `ARBOR_PORT`) with Arbor's scripted client: sending to an offline player, a crash, the service used by a
second mod, the join notice, read, list, and delete (asks first; `confirm` deletes). Game files are never in this repo (`MC_SERVER_JAR`, the accepted
EULA file); see Arbor's docs. Put `mailboxes.jar` in a server's `mods/` folder.

MIT licence.
