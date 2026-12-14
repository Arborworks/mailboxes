package dev.danielstephenson.arbor.mailboxes;

import dev.danielstephenson.arbor.api.ArborMod;
import dev.danielstephenson.arbor.api.ArgType;
import dev.danielstephenson.arbor.api.CommandSender;
import dev.danielstephenson.arbor.api.DialogAnswer;
import dev.danielstephenson.arbor.api.DialogSpec;
import dev.danielstephenson.arbor.api.ModContext;
import dev.danielstephenson.arbor.api.ModLogger;
import dev.danielstephenson.arbor.api.Node;
import dev.danielstephenson.arbor.api.Player;
import dev.danielstephenson.arbor.api.ScreenEvents;
import dev.danielstephenson.arbor.api.ScreenSession;
import dev.danielstephenson.arbor.api.Text;
import dev.danielstephenson.arbor.api.Ui;
import dev.danielstephenson.arbor.api.UiLimits;
import dev.danielstephenson.arbor.api.UiScreen;
import dev.danielstephenson.arbor.mailboxes.MailStore.Mail;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi.Result;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code /mail}: persistent messages between players, also to players who are offline, kept outside the
 * world save (arbor per-player data). {@code /mail send <player> <text>}, {@code list [unread] [page]},
 * {@code read <id>}, {@code delete <id>}; bare {@code /mail} opens a mailbox screen (Arbor clients) or lists in chat.
 * On join a player is told how many unread messages wait (action bar and a clickable chat line).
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
        ctx.commands().command("mail")
                .literal("send", c -> c.argument("player", ArgType.WORD).suggests(this::suggestRecipients).argument("text", ArgType.TEXT)
                        .executes(s -> player(s, me -> chatSend(me, s.args().string("player"), s.args().string("text")))))
                .literal("list", c -> c.optionalArgument("options", ArgType.TEXT)
                        .executes(s -> player(s, me -> list(me, s.args().has("options") ? s.args().string("options").strip() : ""))))
                .literal("unread", c -> c.optionalArgument("page", ArgType.INTEGER)
                        .executes(s -> player(s, me -> list(me, "unread" + (s.args().has("page") ? " " + s.args().integer("page") : "")))))
                .literal("read", c -> c.argument("id", ArgType.INTEGER)
                        .executes(s -> player(s, me -> read(me, s.args().integer("id")))))
                .literal("delete", c -> c.argument("id", ArgType.INTEGER)
                        .optionalArgument("confirm", ArgType.WORD)
                        .executes(s -> player(s, me -> delete(me, s.args().integer("id"),
                                s.args().has("confirm") && s.args().string("confirm").equalsIgnoreCase("confirm")))))
                .literal("inbox", c -> c.executes(s -> player(s, this::openInbox)))
                .literal("dialog", c -> c.executes(s -> player(s, me -> inboxDialog(me, ""))))
                .literal("help", c -> c.executes(s -> player(s, this::help)))
                .executes(s -> player(s, this::openInbox));
        ctx.events().onPlayerJoin(this::onJoin);
        log.info("loaded: /mail (send, list, read, delete), service MailboxesApi (game " + ctx.gameVersion() + ")");
    }

    private void player(CommandSender sender, Consumer<Player> then) {
        Optional<Player> who = sender.player();
        if (who.isEmpty()) {
            sender.reply("Only players have a mailbox.");
            return;
        }
        then.accept(who.get());
    }

    private static String plural(int n) {
        return n + " unread message" + (n == 1 ? "" : "s");
    }

    private void onJoin(Player p) {
        if (!joinNotice) {
            return;
        }
        int n = store.unread(p.uuid());
        if (n > 0) {
            // a moment later, so it is not lost among the join messages
            context.scheduler().runLater(40, () -> {
                notice(p, "You have " + plural(n) + ".");
                log.info("told " + p.name() + " about " + n + " unread message(s)");
            });
        }
    }

    /** The action bar (seen at once) plus a clickable chat line that opens the mailbox. */
    private void notice(Player p, String text) {
        p.sendActionBar(text);
        p.sendMessage(Text.literal(text + " ").append(Text.literal("[Open mailbox]").color("green").underline()
                .runCommand("/mail").hover("Open your mailbox (/mail)")));
    }

    private void markRead(Player me, int id) {
        if (!store.markRead(me.uuid(), id)) {
            log.warn("could not save that message #" + id + " of " + me.name() + " is read (the save failed); it stays unread");
        }
    }

    /** Deletes one message; false (with a line to the player) when the save failed and nothing changed. */
    private boolean tryDelete(Player me, int id) {
        try {
            return store.delete(me.uuid(), id);
        } catch (java.io.UncheckedIOException e) {
            me.sendMessage("Message #" + id + " could not be deleted just now (the server could not save). Nothing was changed.");
            log.warn("could not delete message #" + id + " of " + me.name() + ": " + e.getMessage());
            return false;
        }
    }

    private void help(Player me) {
        me.sendMessage("Mailbox: /mail opens it. Commands:");
        me.sendMessage("/mail send <player> <text> - write to a player, online or not");
        me.sendMessage("/mail list [unread] [page] - your messages, newest first (/mail unread for new ones)");
        me.sendMessage("/mail read <id> - read one; /mail delete <id> - delete one for good (asks you to confirm)");
    }

    /** Tab completion for {@code /mail send <player>}: every player this server has seen, online or not (Arbor 0.8.0). */
    private List<String> suggestRecipients(CommandSender sender, String partial) {
        return context.server().knownPlayerNames();
    }

    // ---- the screen (Arbor clients); everyone else gets the chat versions below

    /** One open screen of one player: the current view's buttons, and the events routed to them. */
    private final class Gui implements ScreenEvents {
        final Player me;
        ScreenSession session;
        private Map<String, Consumer<Map<String, String>>> actions = Map.of();

        Gui(Player me) {
            this.me = me;
        }

        /** Shows a view (opens the screen the first time). False when the player's client cannot show it. */
        boolean show(String title, Node root, Map<String, Consumer<Map<String, String>>> actions) {
            this.actions = actions;
            UiScreen ui = UiScreen.builder(title).root(root).build();
            if (session == null) {
                session = me.openScreen(ui, this);
                return session.isOpen();
            }
            return session.replace(ui);
        }

        /** Views without text fields (inbox, message) send their buttons here, not to onSubmit. */
        @Override
        public void onClick(ScreenSession s, String id) {
            onSubmit(s, id, Map.of());
        }

        @Override
        public void onSubmit(ScreenSession s, String id, Map<String, String> fields) {
            Consumer<Map<String, String>> a = actions.get(id);
            if (a != null) {
                a.accept(fields);
            }
        }
    }

    private void openInbox(Player me) {
        Gui gui = new Gui(me);
        if (!inboxView(gui, 1, "")) {
            // no Arbor client: the game's own dialog screen (Arbor 0.8.0), else the chat list
            try {
                inboxDialog(me, "");
            } catch (UnsupportedOperationException | IllegalStateException e) {
                log.info("dialogs are not available for " + me.name() + ": " + e.getMessage());
                list(me, "");
                me.sendMessage("(/mail help lists the commands.)");
            }
        }
    }

    // ---- dialog forms: the game's own dialog screen, for clients without Arbor

    private static final int DIALOG_MESSAGES = 12;

    private void inboxDialog(Player me, String status) {
        List<Mail> mails = new ArrayList<>(store.all(me.uuid()));
        java.util.Collections.reverse(mails); // newest first
        DialogSpec.Builder b = DialogSpec.builder("Mailbox");
        if (!status.isEmpty()) {
            b.body(status);
        }
        if (mails.isEmpty()) {
            b.body("Your mailbox is empty.");
        } else {
            long unread = mails.stream().filter(Mail::unread).count();
            b.body(mails.size() + " message" + (mails.size() == 1 ? "" : "s") + ", " + unread + " unread. Pick one to read.");
            List<DialogSpec.Option> options = new ArrayList<>();
            for (Mail m : mails.subList(0, Math.min(DIALOG_MESSAGES, mails.size()))) {
                options.add(new DialogSpec.Option(Integer.toString(m.id()),
                        "#" + m.id() + (m.unread() ? " [NEW] " : " ") + m.senderName() + ": " + shorten(preview(m.text()), 40)));
            }
            b.options("message", "Message", null, options.toArray(new DialogSpec.Option[0]));
            b.button("read", "Read");
        }
        b.button("compose", "New message").button("close", "Close");
        me.showDialog(b.build(), a -> {
            switch (a.button()) {
                case "read" -> messageDialog(me, Integer.parseInt(a.text("message")));
                case "compose" -> composeDialog(me, "", "", "");
                default -> { }
            }
        });
        log.info(me.name() + " opened the inbox dialog: " + mails.size() + " message(s)");
    }

    private void messageDialog(Player me, int id) {
        Optional<Mail> m = store.get(me.uuid(), id);
        if (m.isEmpty()) {
            inboxDialog(me, "You have no message #" + id + ".");
            return;
        }
        Mail mail = m.get();
        DialogSpec.Builder b = DialogSpec.builder("Message #" + id + " from " + mail.senderName())
                .body(WHEN.format(Instant.ofEpochMilli(mail.sentMillis())))
                .body(mail.text());
        if (!mail.senderId().isEmpty()) {
            b.button("reply", "Reply");
        }
        b.button("delete", "Delete").button("back", "Back");
        markRead(me, id);
        log.info(me.name() + " read message #" + id + " from " + mail.senderName() + " (dialog)");
        me.showDialog(b.build(), a -> {
            switch (a.button()) {
                case "reply" -> composeDialog(me, mail.senderName(), "", "");
                case "delete" -> confirmDeleteDialog(me, id, mail.sentMillis());
                default -> inboxDialog(me, "");
            }
        });
    }

    /** The dialog's Delete asks first too: a yes/no step that names the message and checks it is still the same one. */
    private void confirmDeleteDialog(Player me, int id, long sentMillis) {
        DialogSpec.Builder b = DialogSpec.builder("Delete message #" + id + "?")
                .body("Delete message #" + id + " for good? This cannot be undone.")
                .button("yes", "Delete it").button("no", "Keep it");
        me.showDialog(b.build(), a -> {
            if (!a.button().equals("yes")) {
                inboxDialog(me, "");
                return;
            }
            Optional<Mail> now = store.get(me.uuid(), id);
            if (now.isEmpty() || now.get().sentMillis() != sentMillis) {
                inboxDialog(me, "That message is gone or changed; nothing was deleted.");
            } else if (tryDelete(me, id)) {
                log.info(me.name() + " deleted message #" + id + " (dialog)");
                inboxDialog(me, "Deleted message #" + id + ".");
            } else {
                inboxDialog(me, "Message #" + id + " was not deleted.");
            }
        });
    }

    private void composeDialog(Player me, String to, String text, String status) {
        DialogSpec.Builder b = DialogSpec.builder("New message");
        if (!status.isEmpty()) {
            b.body(status);
        }
        b.text("to", "To (a player who has joined)", to, 16)
                .textArea("message", "Message", text, Math.min(maxLength, DialogSpec.MAX_TEXT), 6)
                .button("send", "Send").button("cancel", "Cancel");
        me.showDialog(b.build(), a -> {
            if (!a.button().equals("send")) {
                inboxDialog(me, "");
                return;
            }
            Outcome o = deliver(me, a.text("to").strip(), a.text("message"));
            if (o.ok()) {
                me.sendMessage(o.message());
                inboxDialog(me, o.message());
            } else {
                composeDialog(me, a.text("to"), a.text("message"), o.message()); // keep what was typed
            }
        });
    }

    private static String shorten(String s, int max) {
        return s.length() > max ? s.substring(0, max - 3) + "..." : s;
    }

    private boolean inboxView(Gui gui, int page, String status) {
        Player me = gui.me;
        List<Mail> mails = store.all(me.uuid());
        int pages = Math.max(1, (mails.size() + PAGE - 1) / PAGE);
        int pg = Math.min(Math.max(1, page), pages);
        List<Node> col = new ArrayList<>();
        if (!status.isEmpty()) {
            col.add(Ui.label(status));
        }
        col.add(Ui.label(mails.isEmpty() ? "Your mailbox is empty. New message writes one."
                : mails.size() + " message" + (mails.size() == 1 ? "" : "s") + ", " + store.unread(me.uuid())
                        + " unread. Page " + pg + "/" + pages));
        Map<String, Consumer<Map<String, String>>> act = new HashMap<>();
        for (int i = mails.size() - 1 - (pg - 1) * PAGE, n = 0; i >= 0 && n < PAGE; i--, n++) {
            Mail m = mails.get(i);
            col.add(Ui.row(Ui.label((m.unread() ? "[NEW] " : "") + "#" + m.id() + " from " + m.senderName() + ": " + preview(m.text())),
                    Ui.button("read-" + m.id(), "Read"), Ui.button("del-" + m.id(), "Delete")));
            act.put("read-" + m.id(), f -> messageView(gui, m.id(), pg));
            act.put("del-" + m.id(), f -> confirmDeleteView(gui, m.id(), pg));
        }
        List<Node> nav = new ArrayList<>();
        if (pg > 1) {
            nav.add(Ui.button("prev", "< Newer"));
            act.put("prev", f -> inboxView(gui, pg - 1, ""));
        }
        if (pg < pages) {
            nav.add(Ui.button("next", "Older >"));
            act.put("next", f -> inboxView(gui, pg + 1, ""));
        }
        nav.add(Ui.button("compose", "New message"));
        act.put("compose", f -> composeView(gui, "", "", ""));
        nav.add(Ui.button("close", "Close"));
        act.put("close", f -> gui.session.close());
        col.add(Ui.row(nav.toArray(new Node[0])));
        return gui.show("Mailbox", Ui.column(col.toArray(new Node[0])), act);
    }

    private void messageView(Gui gui, int id, int fromPage) {
        Player me = gui.me;
        Optional<Mail> m = store.get(me.uuid(), id);
        if (m.isEmpty()) {
            inboxView(gui, fromPage, "That message is already gone.");
            return;
        }
        Mail mail = m.get();
        markRead(me, id);
        log.info(me.name() + " read message #" + id + " from " + mail.senderName());
        Map<String, Consumer<Map<String, String>>> act = new HashMap<>();
        List<Node> btn = new ArrayList<>();
        if (!mail.senderId().isEmpty()) {
            btn.add(Ui.button("reply", "Reply"));
            act.put("reply", f -> composeView(gui, mail.senderName(), "", ""));
        }
        btn.add(Ui.button("delete", "Delete"));
        act.put("delete", f -> confirmDeleteView(gui, id, fromPage));
        btn.add(Ui.button("back", "Back"));
        act.put("back", f -> inboxView(gui, fromPage, ""));
        gui.show("Message #" + id, Ui.column(
                Ui.label("From " + mail.senderName() + ", " + WHEN.format(Instant.ofEpochMilli(mail.sentMillis()))),
                Ui.label(mail.text()), Ui.row(btn.toArray(new Node[0]))), act);
    }

    /** Deleting is permanent, so the screen asks once before it does it. */
    private void confirmDeleteView(Gui gui, int id, int fromPage) {
        Player me = gui.me;
        Optional<Mail> m = store.get(me.uuid(), id);
        if (m.isEmpty()) {
            inboxView(gui, fromPage, "That message is already gone.");
            return;
        }
        Map<String, Consumer<Map<String, String>>> act = new HashMap<>();
        act.put("confirm", f -> {
            boolean ok = tryDelete(me, id);
            if (ok) {
                log.info(me.name() + " deleted message #" + id);
            }
            inboxView(gui, fromPage, ok ? "Deleted message #" + id + "." : "That message is already gone.");
        });
        act.put("keep", f -> inboxView(gui, fromPage, ""));
        gui.show("Delete message #" + id + "?", Ui.column(
                Ui.label("Delete message #" + id + " from " + m.get().senderName() + ": " + preview(m.get().text())),
                Ui.label("This cannot be undone."),
                Ui.row(Ui.button("confirm", "Delete it"), Ui.button("keep", "Keep it"))), act);
    }

    private void composeView(Gui gui, String to, String text, String status) {
        Map<String, Consumer<Map<String, String>>> act = new HashMap<>();
        act.put("send", f -> {
            String name = f.getOrDefault("to", "").strip();
            String body = f.getOrDefault("text", "");
            Outcome o = deliver(gui.me, name, body);
            if (o.ok()) {
                inboxView(gui, 1, o.message());
            } else {
                composeView(gui, name, body, o.message());
            }
        });
        act.put("back", f -> inboxView(gui, 1, ""));
        List<Node> col = new ArrayList<>();
        if (!status.isEmpty()) {
            col.add(Ui.label(status));
        }
        col.add(Ui.label("Send a message to a player who has joined this server (online or not)."));
        col.add(Ui.textField("to", "Player name", to));
        col.add(Ui.textField("text", "Message (at most " + Math.min(maxLength, UiLimits.MAX_FIELD_VALUE) + " characters)", text));
        col.add(Ui.row(Ui.button("send", "Send"), Ui.button("back", "Back")));
        gui.show("New message", Ui.column(col.toArray(new Node[0])), act);
    }

    private static String preview(String text) {
        String t = text.replace('\n', ' ');
        return t.length() > 40 ? t.substring(0, 40) + "..." : t;
    }

    // ---- sending, shared by the command and the screen

    private record Outcome(boolean ok, String message) { }

    private Outcome deliver(Player me, String name, String raw) {
        if (name.isEmpty()) {
            return new Outcome(false, "Type the name of the player to write to.");
        }
        Optional<UUID> to = context.server().playerId(name);
        if (to.isEmpty()) {
            log.info(me.name() + " tried to send to unknown player " + name);
            return new Outcome(false, "No player called " + name + " has joined this server, so there is nobody to send to. Check the spelling.");
        }
        if (noSelf && to.get().equals(me.uuid())) {
            return new Outcome(false, "You cannot send a message to yourself.");
        }
        String text = raw.strip();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        Result r;
        try {
            r = store.deliver(to.get(), me.uuid().toString(), me.name(), text, maxLength, maxBox);
        } catch (java.io.UncheckedIOException e) {
            log.warn(me.name() + " tried to send to " + name + " but the mailbox could not be saved: " + e.getMessage());
            return new Outcome(false, "The message could not be saved just now, so nothing was sent. Try again in a moment.");
        }
        return switch (r) {
            case DELIVERED -> {
                log.info(me.name() + " sent a message to " + name + " (" + to.get() + ")");
                notifyOnline(to.get(), me.name());
                yield new Outcome(true, "Sent to " + name + ".");
            }
            case TEXT_EMPTY -> new Outcome(false, "The message is empty: write something after the name.");
            case TEXT_TOO_LONG -> new Outcome(false, "The message is too long (at most " + maxLength + " characters).");
            case MAILBOX_FULL -> new Outcome(false, name + "'s mailbox is full; nothing was sent.");
        };
    }

    private void chatSend(Player me, String name, String text) {
        me.sendMessage(deliver(me, name, text).message());
    }

    private void notifyOnline(UUID to, String from) {
        context.server().player(to).ifPresent(p -> notice(p, "New message from " + from + "."));
    }

    // ---- chat versions (also the fallback without Arbor on the client)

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
            me.sendMessage(only ? "You have no unread messages." : "Your mailbox is empty. /mail send <player> <text> writes one.");
            log.info(me.name() + " listed: 0 messages");
            return;
        }
        int pages = (mails.size() + PAGE - 1) / PAGE;
        page = Math.min(page, pages);
        me.sendMessage((only ? "Unread messages" : "Messages") + " (" + mails.size() + "), page " + page + "/" + pages + ":");
        // newest first
        for (int i = mails.size() - 1 - (page - 1) * PAGE, n = 0; i >= 0 && n < PAGE; i--, n++) {
            Mail m = mails.get(i);
            String line = "#" + m.id() + (m.unread() ? " [NEW] " : " ") + "from " + m.senderName() + ": " + preview(m.text());
            me.sendMessage(Text.literal(line).runCommand("/mail read " + m.id()).hover("Click to read #" + m.id()));
        }
        if (page < pages) {
            me.sendMessage("More: /mail list " + (only ? "unread " : "") + (page + 1));
        }
        log.info(me.name() + " listed: " + mails.size() + " message(s)" + (only ? " (unread)" : ""));
    }

    private void read(Player me, int id) {
        Optional<Mail> m = store.get(me.uuid(), id);
        if (m.isEmpty()) {
            me.sendMessage("You have no message #" + id + ". /mail list shows your messages.");
            return;
        }
        Mail mail = m.get();
        me.sendMessage("Message #" + id + " from " + mail.senderName() + ", " + WHEN.format(Instant.ofEpochMilli(mail.sentMillis())) + ":");
        me.sendMessage(mail.text());
        if (!mail.senderId().isEmpty()) {
            me.sendMessage(Text.literal("[Reply]").color("green").suggestCommand("/mail send " + mail.senderName() + " ")
                    .append(Text.literal(" [Delete]").color("red").runCommand("/mail delete " + id)
                            .hover("Asks to confirm before deleting")));
        }
        markRead(me, id);
        log.info(me.name() + " read message #" + id + " from " + mail.senderName());
    }

    private final Confirm confirm = new Confirm();

    /** Deleting asks first: {@code /mail delete <id>} only asks, {@code ... confirm} deletes (within 30 seconds). */
    private void delete(Player me, int id, boolean confirmed) {
        Optional<Mail> mail = store.get(me.uuid(), id);
        if (mail.isEmpty()) {
            me.sendMessage("You have no message #" + id + ".");
            return;
        }
        // the question names the message itself (its send time), so a confirm never deletes a different message that now has this number
        String target = "mail delete " + id + "@" + mail.get().sentMillis();
        if (!confirmed) {
            confirm.ask(me.uuid(), target);
            Confirm.prompt(me, "Delete message #" + id + " from " + mail.get().senderName() + " for good? This cannot be undone.",
                    "mail delete " + id + " confirm");
            return;
        }
        if (!confirm.take(me.uuid(), target)) {
            me.sendMessage("Nothing to confirm: run /mail delete " + id + " first (a request lasts " + Confirm.TTL_SECONDS
                    + " seconds). Nothing was deleted.");
            return;
        }
        if (tryDelete(me, id)) {
            me.sendMessage("Deleted message #" + id + ".");
            log.info(me.name() + " deleted message #" + id);
        } else {
            me.sendMessage("You have no message #" + id + ".");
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
