# Changelog

## Unreleased

- `/mail delete <id>` (and the `[Delete]` link in `/mail read`) asks first with a clickable [Confirm] (or the command to type) that runs `/mail delete <id> confirm`; a request lasts 30 seconds per player and message. `confirm` without a request does nothing. The mailbox screen still has its own confirmation.
- The message dialog's Delete button now asks too (a Delete it / Keep it step). The question names the message itself: if message numbers changed meanwhile, nothing is deleted.
- Scripts, command blocks or macros that ran `/mail delete <id>` as a player now get the question and must send `/mail delete <id> confirm` as well.
- Docs: the README now matches the code: a send is one write (no id gap after a crash), offline player names for
  `/mail send` already tab-complete (no longer listed as missing or as an Arbor gap), the screen's and the dialog's
  Delete ask first, the dialog picker shows the 12 newest messages, `/mail help` is several lines, a blank
  `MailboxesApi` label shows as "a mod", and the crash and unit tests are named.

## 0.2.1 (2026-12-16)

- A message and its number are now saved together, in one write.
- Fixed: mail can be read while the server cannot save (a full disk); it stays unread. A failed send or delete now tells the player that nothing was changed.

## 0.2.0 (2026-12-15)

- `/mail send <player>` tab-completes the names of players the server has seen, online or not (Arbor 0.8.0 `suggests` and
  `Server.knownPlayerNames`; works on unmodified clients).
- **Dialog forms for clients without Arbor.** Bare `/mail` (and `/mail inbox`) on a client without the Arbor mod now opens the
  game's own dialog screen (Arbor 0.8.0 `Player.showDialog`): pick a message and Read it, Reply, Delete, or write a New
  message (To and Message fields), instead of a chat list. `/mail dialog` opens it on any client. `/mail list` still lists in chat.
- `requires-arbor` is now `0.8.0`.
- `/mail` opens a mailbox screen (Arbor 0.7.0 server screens): messages with Read / Delete, paging, a message view with
  Reply, and a New message form with clearer errors. Clients without Arbor get the chat list.
- `/mail` has real literal subcommands (tab completion) and `/mail help`, `/mail unread [page]`, `/mail inbox`; `list`,
  `read`, `delete` and `send` behave as before. `read` and `delete` now take a number (the game rejects other words).
- The unread notice on join and for new mail also shows in the action bar, with a clickable `[Open mailbox]` in chat;
  listed messages are clickable and a read message offers `[Reply]` / `[Delete]`.
- Clearer empty-mailbox, empty-message and unknown-player texts.
- `requires-arbor` is now `0.7.0`. Stored mail is unchanged.

- Docs: screenshots of the commands in the game (`docs/media/`, `scripts/doc-shots-steps.sh`).
- Recipients are now resolved with Arbor's `Server.playerId` (user cache, case-insensitive, offline players who
  joined before). The mod's own name index is gone; old `name.*` keys in the server data file are ignored and left
  untouched, and mailbox files are unchanged, so existing data loads as before.
- `requires-arbor` is now `0.4.0`.
- `MailboxesApi` is unchanged (`resolve` now delegates to `Server.playerId`).
- Offline-lookup gap marked resolved in the README.

## 0.1.0

- First version: persistent player messages, the `MailboxesApi` service, unread notice on join.
