# Mailboxes (for Arbor)

Persistent messages for players, also to players who are offline, as an [Arbor](https://github.com/Arborworks/arbor)
mod for Minecraft 26.3. A port of the core of the Spigot plugin
[Dans-Plugins/Mailboxes](https://github.com/Dans-Plugins/Mailboxes). Nothing in the game files or the world save
is changed: mail lives in Arbor's side files (`arbor-data/mailboxes/`), so removing the mod leaves the world as it was.

![A chat notice in the game: New message from AliceBot. /mail list unread](docs/media/mail-notice.png)

## Commands

| Command | What it does |
|---|---|
| `/mail send <player> <text>` | Sends a message. The recipient must have joined this server at least once (found through Arbor's user cache, case-insensitive). Quotes around the text are optional. |
| `/mail list [unread] [page]` | Lists your messages, newest first, 8 per page, with a preview. `[NEW]` marks unread ones. |
| `/mail read <id>` | Shows the whole message and marks it read. |
| `/mail delete <id>` | Deletes a message. |

On join a player with unread mail is told how many. A recipient who is online is told at once. Message ids are
per mailbox and never reused.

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

`/mail delete <id>`:

![/mail delete 1 answered with Deleted message #1.](docs/media/mail-delete.png)

The screenshots come from a real 26.3 client; `scripts/doc-shots-steps.sh` takes them again.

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
name to a known player's UUID; `unread(uuid)` counts unread messages.

## Data safety

Every write goes through Arbor's `DataStore` (write to a temporary file, atomic rename), one file per player plus and no
name index (older versions wrote `name.*` keys to the server file; they are ignored and left in place). Sending first advances the mailbox's id counter, then stores the message, so a crash
between the two leaves at most a gap in the ids. `scripts/run-mailboxes-test.sh` kills the server with `kill -9`
right after a send and checks the mail is still there.

## Not ported yet

- Attachments (`-attach`: items sent with a message) and the `maxAttachmentStackSize` / `attachmentsEnabled` options
- Archive and unarchive (`/m archive`), `list archived`
- `/m config` and `/m stats`, welcome message and quotes options, usage reporting (deliberately not ported)
- Permission nodes (Arbor has operator levels only)
- Tab completion of player names and message ids (see Arbor gaps below)
- Importing data from the Spigot plugin (this starts with fresh data)
- Later: mail across a tenant's servers through dsh-link

## Arbor gaps found

- ~~No way to look up an offline player's name or UUID~~ Resolved in Arbor 0.4.0:
  `Server.playerId(name)` reads the game's user cache, so the mod no longer keeps its own name index. Mail still
  cannot go to a player who never joined.
- Commands cannot have literal subcommands or typed argument lists per subcommand, so `/mail` takes one `TEXT` argument
  and parses it; the game client gets no completion for `send`, player names or ids.

Requires Arbor 0.4.0 or newer.

## Build and check

```
JAVA_HOME=<jdk 25> [ARBOR_REPO=<arbor checkout>] ./check.sh
```

Builds `build/libs/mailboxes.jar` against an Arbor checkout, then runs a real 26.3 server (scratch world, loopback only,
port 25624 or `ARBOR_PORT`) with Arbor's scripted client: sending to an offline player, a crash, the service used by a
second mod, the join notice, read, list and delete. Game files are never in this repo (`MC_SERVER_JAR`, the accepted
EULA file); see Arbor's docs. Put `mailboxes.jar` in a server's `mods/` folder.

MIT licence.
