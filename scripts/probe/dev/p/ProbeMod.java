package dev.p;

import dev.danielstephenson.arbor.api.ArborMod;
import dev.danielstephenson.arbor.api.ModContext;
import dev.danielstephenson.arbor.mailboxes.api.MailboxesApi;
import java.util.Optional;
import java.util.UUID;

/** Check-only consumer of the Mailboxes service: once the server has started, sends to "BobBot" if he is known. */
public final class ProbeMod implements ArborMod {
    @Override
    public String id() {
        return "mbx-probe";
    }

    @Override
    public void onLoad(ModContext ctx) {
        MailboxesApi api = ctx.services().lookup(MailboxesApi.class).orElseThrow();
        ctx.events().onServerStarted(server -> {
            Optional<UUID> bob = api.resolve("BobBot");
            if (bob.isEmpty()) {
                ctx.logger().info("probe: BobBot is not known yet");
                return;
            }
            ctx.logger().info("probe: service result " + api.send("ProbeMod", bob.get(), "hello via the service")
                    + ", BobBot unread now " + api.unread(bob.get()));
        });
    }
}
