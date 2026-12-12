package dev.danielstephenson.arbor.mailboxes;

import dev.danielstephenson.arbor.api.ArborMod;
import dev.danielstephenson.arbor.api.ArgType;
import dev.danielstephenson.arbor.api.CommandSender;
import dev.danielstephenson.arbor.api.ModContext;
import dev.danielstephenson.arbor.api.ModLogger;
import dev.danielstephenson.arbor.api.Player;
import dev.danielstephenson.arbor.mailboxes.MailStore.Mail;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi.Result;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code /mail}: persistent messages between players, also to players who are offline, kept outside the
 * world save (arbor per-player data). {@code /mail send <player> <text>}, {@code list [unread] [page]},
 * {@code read <id>}, {@code delete <id>}. On join a player is told how many unread messages wait.
 * Other mods send through the {@link MailboxesApi} service.
 */
public final class Mailboxes implements ArborMod {
    static final int PAGE = 8;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private ModContext context;
    private ModLogger log;
    private MailStore store;
    private int maxLength;
    private int maxBox;
    private boolean noSelf;
    private boolean joinNotice;

    @Override
    public String id() {
        return "mailboxes";
    }

    @Override
    public void onLoad(ModContext ctx) {
        this.context = ctx;
        this.log = ctx.logger();
        this.store = new MailStore(ctx.serverData(), ctx::playerData);
        maxLength = Math.max(1, ctx.config().getInt("maxMessageLength", 500));
        maxBox = Math.max(1, ctx.config().getInt("maxMessagesPerMailbox", 100));
        noSelf = ctx.config().getBoolean("preventSendingToSelf", true);
        joinNotice = ctx.config().getBoolean("unreadNoticeOnJoin", true);

        ctx.services().provide(MailboxesApi.class, new Api());
        ctx.commands().command("mail").optionalArgument("args", ArgType.TEXT).executes(this::run);
        ctx.events().onPlayerJoin(this::onJoin);
        log.info("loaded: /mail (send, list, read, delete), service MailboxesApi (game " + ctx.gameVersion() + ")");
    }

    private void onJoin(Player p) {
        if (!joinNotice) {
            return;
        }
        int n = store.unread(p.uuid());
        if (n > 0) {
            // a moment later, so it is not lost among the join messages
            context.scheduler().runLater(40, () -> {
                p.sendMessage("You have " + n + " unread message" + (n == 1 ? "" : "s") + ". /mail list unread");
                log.info("told " + p.name() + " about " + n + " unread message(s)");
            });
        }
    }

    private void run(CommandSender sender) {
        Optional<Player> who = sender.player();
        if (who.isEmpty()) {
            sender.reply("Only players have a mailbox.");
            return;
        }
        Player me = who.get();
        String line = sender.args().has("args") ? sender.args().string("args").strip() : "";
        String[] w = line.split("\\s+", 3);
        switch (w[0].toLowerCase(java.util.Locale.ROOT)) {
            case "send" -> send(me, w);
            case "list" -> list(me, line.length() > 4 ? line.substring(4).strip() : "");
            case "read", "open" -> withId(me, w, "read", id -> read(me, id));
            case "delete", "remove" -> withId(me, w, "delete", id -> delete(me, id));
            default -> me.sendMessage("Mail: /mail send <player> <text> | /mail list [unread] [page] | /mail read <id> | /mail delete <id>");
        }
    }

    private void send(Player me, String[] w) {
        if (w.length < 3) {
            me.sendMessage("Usage: /mail send <player> <text>");
            return;
        }
        Optional<UUID> to = context.server().playerId(w[1]);
        if (to.isEmpty()) {
            me.sendMessage("No player called " + w[1] + " has joined this server, so there is nobody to send to.");
            log.info(me.name() + " tried to send to unknown player " + w[1]);
            return;
        }
        if (noSelf && to.get().equals(me.uuid())) {
            me.sendMessage("You cannot send a message to yourself.");
            return;
        }
        String text = w[2].strip();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        Result r = store.deliver(to.get(), me.uuid().toString(), me.name(), text, maxLength, maxBox);
        switch (r) {
            case DELIVERED -> {
                me.sendMessage("Sent to " + w[1] + ".");
                log.info(me.name() + " sent a message to " + w[1] + " (" + to.get() + ")");
                notifyOnline(to.get(), me.name());
            }
            case TEXT_EMPTY -> me.sendMessage("The message is empty.");
            case TEXT_TOO_LONG -> me.sendMessage("The message is too long (at most " + maxLength + " characters).");
            case MAILBOX_FULL -> me.sendMessage(w[1] + "'s mailbox is full; nothing was sent.");
        }
    }

    private void notifyOnline(UUID to, String from) {
        context.server().player(to).ifPresent(p -> p.sendMessage("New message from " + from + ". /mail list unread"));
    }

    private void list(Player me, String rest) {
        boolean unreadOnly = false;
        int page = 1;
        for (String t : rest.isEmpty() ? new String[0] : rest.split("\\s+")) {
            if (t.equalsIgnoreCase("unread")) {
                unreadOnly = true;
            } else {
                try {
                    page = Math.max(1, Integer.parseInt(t));
                } catch (NumberFormatException e) {
                    me.sendMessage("Usage: /mail list [unread] [page]");
                    return;
                }
            }
        }
        final boolean only = unreadOnly;
        List<Mail> mails = store.all(me.uuid()).stream().filter(m -> !only || m.unread()).toList();
        if (mails.isEmpty()) {
            me.sendMessage(only ? "You have no unread messages." : "Your mailbox is empty.");
            log.info(me.name() + " listed: 0 messages");
            return;
        }
        int pages = (mails.size() + PAGE - 1) / PAGE;
        page = Math.min(page, pages);
        me.sendMessage((only ? "Unread messages" : "Messages") + " (" + mails.size() + "), page " + page + "/" + pages + ":");
        // newest first
        for (int i = mails.size() - 1 - (page - 1) * PAGE, n = 0; i >= 0 && n < PAGE; i--, n++) {
            Mail m = mails.get(i);
            String preview = m.text().length() > 40 ? m.text().substring(0, 40) + "..." : m.text();
            me.sendMessage("#" + m.id() + (m.unread() ? " [NEW] " : " ") + "from " + m.senderName() + ": " + preview);
        }
        log.info(me.name() + " listed: " + mails.size() + " message(s)" + (only ? " (unread)" : ""));
    }

    private void read(Player me, int id) {
        Optional<Mail> m = store.get(me.uuid(), id);
        if (m.isEmpty()) {
            me.sendMessage("You have no message #" + id + ".");
            return;
        }
        Mail mail = m.get();
        me.sendMessage("Message #" + id + " from " + mail.senderName() + ", " + WHEN.format(Instant.ofEpochMilli(mail.sentMillis())) + ":");
        me.sendMessage(mail.text());
        store.markRead(me.uuid(), id);
        log.info(me.name() + " read message #" + id + " from " + mail.senderName());
    }

    private void delete(Player me, int id) {
        if (store.delete(me.uuid(), id)) {
            me.sendMessage("Deleted message #" + id + ".");
            log.info(me.name() + " deleted message #" + id);
        } else {
            me.sendMessage("You have no message #" + id + ".");
        }
    }

    private static void withId(Player me, String[] w, String verb, java.util.function.IntConsumer then) {
        if (w.length < 2) {
            me.sendMessage("Usage: /mail " + verb + " <id>");
            return;
        }
        try {
            then.accept(Integer.parseInt(w[1].replace("#", "")));
        } catch (NumberFormatException e) {
            me.sendMessage("Not a message id: " + w[1]);
        }
    }

    private final class Api implements MailboxesApi {
        @Override
        public Result send(String senderLabel, UUID recipient, String text) {
            Result r = store.deliver(recipient, "", senderLabel == null || senderLabel.isBlank() ? "a mod" : senderLabel,
                    text, maxLength, maxBox);
            if (r == Result.DELIVERED) {
                log.info("service: message from " + senderLabel + " to " + recipient);
                notifyOnline(recipient, senderLabel);
            }
            return r;
        }

        @Override
        public Optional<UUID> resolve(String playerName) {
            return context.server().playerId(playerName);
        }

        @Override
        public int unread(UUID player) {
            return store.unread(player);
        }
    }
}
