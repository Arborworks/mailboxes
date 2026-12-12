package dev.danielstephenson.arbor.mailboxes.api;

import java.util.Optional;
import java.util.UUID;

/**
 * The service the Mailboxes mod offers other mods. A dependent mod lists {@code depends=mailboxes} in its
 * descriptor, compiles against mailboxes.jar and looks it up:
 * <pre>
 *   context.services().lookup(MailboxesApi.class).ifPresent(api -> api.send("MyMod", uuid, "Your quest is done"));
 * </pre>
 * Call it on the server thread.
 */
public interface MailboxesApi {
    /** Why a message was not delivered. */
    enum Result { DELIVERED, TEXT_EMPTY, TEXT_TOO_LONG, MAILBOX_FULL }

    /**
     * Sends a message from a mod to a player (online or not). The message shows as "from {@code senderLabel}"
     * (usually the mod's name); it is stored before this returns.
     */
    Result send(String senderLabel, UUID recipient, String text);

    /** The UUID of a player who has joined this server before (case-insensitive name), if known (arbor's user cache; never asks Mojang). */
    Optional<UUID> resolve(String playerName);

    /** How many unread messages the player has. */
    int unread(UUID player);
}
