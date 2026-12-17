package dev.danielstephenson.arbor.mailboxes;

import dev.danielstephenson.arbor.api.DataStore;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi.Result;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * All mail, on top of arbor's {@link DataStore} (every change is an atomic whole-file replace, so a crash
 * leaves the old or the new file, never half). One side file per player holds that player's mailbox:
 * {@code mail.<id>} keys plus {@code next}, the next id. Names are not stored here: recipients are found with
 * arbor's {@code Server.playerId}. Old {@code name.*} keys that earlier versions wrote to the server file are
 * no longer read and are left alone.
 *
 * <p>Sending is one write ({@link DataStore#setAll}): the message and the advanced {@code next} are saved together or
 * not at all, so a crash leaves the old mailbox or the new one, never a gap in the ids and never a reused id.
 * Mail holds text only (no items, no coins), so nothing here can be copied by a stop in the middle of a save.
 */
final class MailStore {
    /** One stored message. {@code senderId} is empty for messages from mods. */
    record Mail(int id, long sentMillis, boolean unread, String senderId, String senderName, String text) { }

    private static final String PREFIX = "mail.";
    private final DataStore server;
    private final Function<UUID, DataStore> players;

    MailStore(DataStore server, Function<UUID, DataStore> players) {
        this.server = server;
        this.players = players;
    }

    // ---- mail ----

    synchronized Result deliver(UUID to, String senderId, String senderName, String text, int maxLength, int maxBox) {
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty()) {
            return Result.TEXT_EMPTY;
        }
        if (clean.length() > maxLength) {
            return Result.TEXT_TOO_LONG;
        }
        DataStore box = players.apply(to);
        if (count(box) >= maxBox) {
            return Result.MAILBOX_FULL;
        }
        int id = nextId(box);
        String label = senderName.replace('|', '/').replace('\n', ' ').strip();
        java.util.Map<String, String> both = new java.util.LinkedHashMap<>();
        both.put("next", Integer.toString(id + 1));
        both.put(PREFIX + id, System.currentTimeMillis() + "|1|" + senderId + "|" + label + "|" + clean);
        box.setAll(both);   // DELIVERED only after this returned: a failed save throws and nothing was stored
        return Result.DELIVERED;
    }

    /** All messages, oldest first. Entries that do not parse are skipped, never deleted. */
    synchronized List<Mail> all(UUID owner) {
        DataStore box = players.apply(owner);
        List<Mail> out = new ArrayList<>();
        for (String k : box.keys()) {
            if (k.startsWith(PREFIX)) {
                parse(k, box.get(k).orElse("")).ifPresent(out::add);
            }
        }
        out.sort(Comparator.comparingInt(Mail::id));
        return out;
    }

    synchronized Optional<Mail> get(UUID owner, int id) {
        DataStore box = players.apply(owner);
        return box.get(PREFIX + id).flatMap(v -> parse(PREFIX + id, v));
    }

    /**
     * Marks a message read. A save that fails (disk full) must not stop the player reading it: false means the mark
     * was not saved and the message stays unread.
     */
    synchronized boolean markRead(UUID owner, int id) {
        try {
            DataStore box = players.apply(owner);
            Optional<String> v = box.get(PREFIX + id);
            if (v.isPresent()) {
                String[] f = v.get().split("\\|", 5);
                if (f.length == 5 && f[1].equals("1")) {
                    box.set(PREFIX + id, f[0] + "|0|" + f[2] + "|" + f[3] + "|" + f[4]);
                }
            }
            return true;
        } catch (java.io.UncheckedIOException e) {
            return false;
        }
    }

    synchronized boolean delete(UUID owner, int id) {
        DataStore box = players.apply(owner);
        if (box.get(PREFIX + id).isEmpty()) {
            return false;
        }
        box.remove(PREFIX + id);
        return true;
    }

    synchronized int unread(UUID owner) {
        return (int) all(owner).stream().filter(Mail::unread).count();
    }

    private static int count(DataStore box) {
        return (int) box.keys().stream().filter(k -> k.startsWith(PREFIX)).count();
    }

    /** One more than anything ever used here, so an id is never handed out twice. */
    private static int nextId(DataStore box) {
        int next = 1;
        try {
            next = Integer.parseInt(box.get("next", "1"));
        } catch (NumberFormatException ignored) {
            // fall through to the scan below
        }
        for (String k : box.keys()) {
            if (k.startsWith(PREFIX)) {
                try {
                    next = Math.max(next, Integer.parseInt(k.substring(PREFIX.length())) + 1);
                } catch (NumberFormatException ignored) {
                    // not one of ours
                }
            }
        }
        return next;
    }

    private static Optional<Mail> parse(String key, String value) {
        String[] f = value.split("\\|", 5);
        if (f.length != 5) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Mail(Integer.parseInt(key.substring(PREFIX.length())), Long.parseLong(f[0]),
                    f[1].equals("1"), f[2], f[3], f[4]));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
