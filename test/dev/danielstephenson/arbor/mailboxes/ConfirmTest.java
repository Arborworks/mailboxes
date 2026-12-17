package dev.danielstephenson.arbor.mailboxes;

import java.util.UUID;

/** Plain-main checks of the confirm step (no game). */
public final class ConfirmTest {
    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("FAIL: " + what);
        }
        System.out.println("ok   " + what);
    }

    public static void main(String[] args) {
        long[] now = {1000};
        Confirm c = new Confirm(() -> now[0]);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        check(!c.take(a, "mail delete 1@5"), "confirm without a question does nothing");
        c.ask(a, "mail delete 1@5");
        check(!c.take(b, "mail delete 1@5"), "another player cannot take it");
        check(!c.take(a, "mail delete 1@6"), "a different message (same number, other send time) cannot take it");
        check(c.take(a, "mail delete 1@5"), "the asked player takes it");
        check(!c.take(a, "mail delete 1@5"), "it works once");
        c.ask(a, "mail delete 2@7");
        now[0] += Confirm.TTL_SECONDS * 1000L;
        check(!c.take(a, "mail delete 2@7"), "it expires");
        System.out.println("ConfirmTest: PASS");
    }
}
