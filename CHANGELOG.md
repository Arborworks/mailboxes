# Changelog

## Unreleased

- Docs: screenshots of the commands in the game (`docs/media/`, `scripts/doc-shots-steps.sh`).
- Recipients are now resolved with Arbor's `Server.playerId` (user cache, case-insensitive, offline players who
  joined before). The mod's own name index is gone; old `name.*` keys in the server data file are ignored and left
  untouched, and mailbox files are unchanged, so existing data loads as before.
- `requires-arbor` is now `0.4.0`.
- `MailboxesApi` is unchanged (`resolve` now delegates to `Server.playerId`).
- Offline-lookup gap marked resolved in the README.

## 0.1.0

- First version: persistent player messages, the `MailboxesApi` service, unread notice on join.
