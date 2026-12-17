package dev.danielstephenson.arbor.mailboxes;

import dev.danielstephenson.arbor.api.DataStore;
import dev.danielstephenson.arbor.api.ModLogger;
import dev.danielstephenson.arbor.api.Player;
import dev.danielstephenson.arbor.fakes.Fakes;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi.Result;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Kill harness for the mailbox store (no game, one JVM): every mutating action runs on a disk whose Nth write kills the
 * process (an Error nothing catches) and, in a second run, throws and lets the mod go on (a full disk); after a kill the
 * store is opened again on what the disk held. Proves what the mod's own sequence of writes does; it is not a real kill
 * of a real server. Mail holds text only, so the invariants are: the mailbox is exactly the one before or the one after
 * the action, an id is never reused, and DELIVERED is only returned for mail that is on disk.
 */
public final class MailCrashTest {
    static int failures;
    static int checks;
    static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-0000000000b0");
    static final UUID CAT = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    static final class Kill extends Error { }

    static final class Disk {
        final Map<String, TreeMap<String, String>> files = new HashMap<>();
        int writes;
        int killAt;
        int failAt;
        Disk copy() { Disk d = new Disk(); files.forEach((k, v) -> d.files.put(k, new TreeMap<>(v))); return d; }
        TreeMap<String, String> file(String n) { return files.computeIfAbsent(n, k -> new TreeMap<>()); }
        void write(String name, Map<String, String> changes) {
            TreeMap<String, String> next = new TreeMap<>(file(name));
            boolean changed = false;
            for (var e : changes.entrySet()) {
                String old = e.getValue() == null ? next.remove(e.getKey()) : next.put(e.getKey(), e.getValue());
                changed |= !java.util.Objects.equals(old, e.getValue());
            }
            if (!changed) { return; }
            writes++;
            if (writes == killAt) { throw new Kill(); }
            if (writes == failAt) { throw new java.io.UncheckedIOException("injected: disk full", new java.io.IOException("disk full")); }
            files.put(name, next);
        }
    }

    static class Store implements DataStore {
        final Disk disk; final String name;
        Store(Disk d, String n) { disk = d; name = n; }
        @Override public Optional<String> get(String k) { return Optional.ofNullable(disk.file(name).get(k)); }
        @Override public void set(String k, String v) { Map<String, String> m = new HashMap<>(); m.put(k, v); disk.write(name, m); }
        @Override public void remove(String k) { set(k, null); }
        @Override public Set<String> keys() { return new TreeSet<>(disk.file(name).keySet()); }
        @Override public void setAll(Map<String, String> c) { disk.write(name, c); }
        @Override public void removeAll(Collection<String> ks) { Map<String, String> m = new HashMap<>(); ks.forEach(k -> m.put(k, null)); disk.write(name, m); }
    }

    static MailStore open(Disk d) {
        return new MailStore(new Store(d, "server"), id -> new Store(d, "p:" + id));
    }

    /** The mailbox as a player would see it: id, unread, text (timestamps left out). */
    static String view(Disk d, UUID owner) {
        StringBuilder sb = new StringBuilder();
        for (MailStore.Mail m : open(d).all(owner)) {
            sb.append('#').append(m.id()).append(m.unread() ? "N:" : "r:").append(m.text()).append(';');
        }
        return sb.toString();
    }

    interface Act { Object run(MailStore s) throws Exception; }

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) { failures++; System.out.println("FAIL " + what); }
    }

    /** Seeds a mailbox, runs the action at every kill point and every failure point, restarts, and checks. */
    static void scene(String name, Act setup, Act act, boolean alsoStateKeys) throws Exception {
        Disk dry = new Disk();
        setup.run(open(dry));
        String before = view(dry, BOB);
        String beforeRaw = norm(dry.file("p:" + BOB));
        dry.writes = 0;
        Object dryResult = act.run(open(dry));
        String after = view(dry, BOB);
        String afterRaw = norm(dry.file("p:" + BOB));
        int total = dry.writes;
        List<String> bad = new ArrayList<>();
        for (int mode = 0; mode < 2; mode++) {
            for (int n = 1; n <= total; n++) {
                Disk d = new Disk();
                setup.run(open(d));
                d.writes = 0;
                if (mode == 0) { d.killAt = n; } else { d.failAt = n; }
                Object result = null;
                try {
                    result = act.run(open(d));
                } catch (Kill k) {
                    // the process died here
                } catch (java.io.UncheckedIOException e) {
                    // the mod keeps running; the caller saw the exception
                }
                d.killAt = 0; d.failAt = 0;
                String tag = name + (mode == 0 ? " kill before write " : " write fails: ") + n + "/" + total;
                String now = view(d, BOB);
                String raw = norm(d.file("p:" + BOB));
                boolean strictOk = alsoStateKeys ? (raw.equals(beforeRaw) || raw.equals(afterRaw)) : (now.equals(before) || now.equals(after));
                if (!strictOk && !name.contains("id must not")) {   // that scene is two actions: its middle state is legitimate
                     bad.add(tag + ": the mailbox is neither the one before nor the one after: " + raw); }
                if (result == Result.DELIVERED && !now.equals(after)) { bad.add(tag + ": DELIVERED returned but the mail is not on disk"); }
                // the next message must never reuse an id or overwrite what is there
                MailStore again = open(d);
                Result r2 = again.deliver(BOB, CAT.toString(), "Cat", "second", 500, 100);
                Map<Integer, String> byId = new HashMap<>();
                for (MailStore.Mail m : again.all(BOB)) { byId.put(m.id(), m.text()); }
                if (r2 != Result.DELIVERED || !byId.containsValue("second")) { bad.add(tag + ": the next message was not stored"); }
                if (!byId.values().containsAll(textsOf(now))) { bad.add(tag + ": a message was overwritten by the next one"); }
            }
        }
        checks += total * 2;
        System.out.println(name + ": " + total + " write(s)" + (dryResult == null ? "" : ", result " + dryResult));
        if (bad.isEmpty()) { System.out.println("ok   " + name); } else { failures += bad.size(); bad.forEach(b -> System.out.println("FAIL " + b)); }
    }

    static String norm(Map<String, String> f) { return f.toString().replaceAll("=\\d{13}\\|", "=T|"); }

    static List<String> textsOf(String view) {
        List<String> out = new ArrayList<>();
        for (String e : view.split(";")) {
            int i = e.indexOf(':');
            if (i > 0) { out.add(e.substring(i + 1)); }
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        Act seed = s -> { s.deliver(BOB, CAT.toString(), "Cat", "one", 500, 100); s.deliver(BOB, CAT.toString(), "Cat", "two", 500, 100); return null; };
        scene("send", seed, s -> s.deliver(BOB, CAT.toString(), "Cat", "hello", 500, 100), true);
        scene("send to an empty mailbox", s -> null, s -> s.deliver(BOB, CAT.toString(), "Cat", "hello", 500, 100), true);
        scene("mark read", seed, s -> { s.markRead(BOB, 1); return null; }, true);
        scene("delete", seed, s -> { s.delete(BOB, 1); return null; }, true);
        scene("delete then send (the id must not come back)", seed, s -> { s.delete(BOB, 2); return s.deliver(BOB, CAT.toString(), "Cat", "three", 500, 100); }, false);
        scene("send to a full mailbox", seed, s -> s.deliver(BOB, CAT.toString(), "Cat", "late", 500, 2), true);

        // a failed save must not stop a player reading: markRead reports false and does not throw
        Disk d = new Disk();
        MailStore st = open(d);
        st.deliver(BOB, CAT.toString(), "Cat", "read me", 500, 100);
        d.failAt = d.writes + 1;
        boolean threw = false;
        try { st.markRead(BOB, 1); } catch (RuntimeException e) { threw = true; }
        check(!threw, "markRead with a failing disk does not throw (the message can still be shown)");
        check(st.get(BOB, 1).map(MailStore.Mail::unread).orElse(false), "the message is still unread after the failed mark");

        // damaged or newer data is skipped, never deleted, and never wipes the box
        Disk e = new Disk();
        e.file("p:" + BOB).put("mail.1", "garbage");
        e.file("p:" + BOB).put("mail.2", "1|1|x|Cat|ok");
        e.file("p:" + BOB).put("mail.3", "1|1|x|Cat|a newer|format|with|more|fields");
        e.file("p:" + BOB).put("next", "not a number");
        MailStore es = open(e);
        check(es.all(BOB).size() >= 2, "bad entries are skipped: " + es.all(BOB).size());
        es.deliver(BOB, CAT.toString(), "Cat", "after the damage", 500, 100);
        check(e.file("p:" + BOB).containsKey("mail.1") && e.file("p:" + BOB).containsKey("mail.4"), "damaged entry kept, new id above all of them");

        // a file that cannot be read fails the send; it never looks like an empty mailbox
        Disk u = new Disk();
        u.file("p:" + BOB).put("mail.1", "1|1|x|Cat|keep");
        MailStore unreadable = new MailStore(new Store(u, "server"), id -> new Store(u, "p:" + id) {
            @Override public Set<String> keys() { throw new java.io.UncheckedIOException("locked", new java.io.IOException("locked")); }
        });
        boolean failed = false;
        try { unreadable.deliver(BOB, CAT.toString(), "Cat", "x", 500, 100); } catch (java.io.UncheckedIOException ex) { failed = true; }
        check(failed && u.file("p:" + BOB).size() == 1, "an unreadable mailbox fails the send and is left alone");

        if (failures > 0) { System.out.println(failures + " failure(s) in " + checks + " checks"); System.exit(1); }
        System.out.println("MailCrashTest: PASS (" + checks + " checks)");
    }
}
