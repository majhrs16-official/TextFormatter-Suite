package me.majhrs16.suite.api.discord;

/**
 * Neutral native operation executed by a {@link DiscordConnection}.
 *
 * <p>These records carry only strings, integers and reasons. No JDA, HTTP or
 * transport type crosses this boundary: the adapter translates each operation
 * into its own SDK calls, and the sink publishes the matching surface entry.
 * An adapter that cannot execute a published operation must fail explicitly;
 * it must never treat the operation as a no-op.</p>
 */
public sealed interface DiscordOperation {

    /**
     * Creates a text channel in a guild.
     *
     * @param guildId numeric guild id
     * @param name    channel name
     * @param topic   optional topic; {@code null} when absent
     */
    record CreateChannel(String guildId, String name, String topic) implements DiscordOperation {
        public CreateChannel {
            guildId = snowflake("guildId", guildId);
            name = text("name", name);
            topic = optionalText(topic);
        }
    }

    /**
     * Deletes a channel.
     *
     * @param channelId numeric channel id
     * @param reason    optional audit-log reason
     */
    record DeleteChannel(String channelId, String reason) implements DiscordOperation {
        public DeleteChannel {
            channelId = snowflake("channelId", channelId);
            reason = optionalText(reason);
        }
    }

    /**
     * Deletes a message from a channel.
     *
     * @param channelId numeric channel id
     * @param messageId numeric message id
     * @param reason    optional audit-log reason
     */
    record DeleteMessage(String channelId, String messageId, String reason)
            implements DiscordOperation {
        public DeleteMessage {
            channelId = snowflake("channelId", channelId);
            messageId = snowflake("messageId", messageId);
            reason = optionalText(reason);
        }
    }

    /**
     * Edits the text content of a message.
     *
     * @param channelId numeric channel id
     * @param messageId numeric message id
     * @param content   new non-blank text content
     */
    record EditMessage(String channelId, String messageId, String content)
            implements DiscordOperation {
        public EditMessage {
            channelId = snowflake("channelId", channelId);
            messageId = snowflake("messageId", messageId);
            content = text("content", content);
        }
    }

    /**
     * Bans a user from a guild.
     *
     * @param guildId              numeric guild id
     * @param userId               numeric user id
     * @param deleteMessageSeconds messages deleted from the last seconds; 0..604800
     * @param reason               optional audit-log reason
     */
    record BanMember(String guildId, String userId, int deleteMessageSeconds, String reason)
            implements DiscordOperation {
        public BanMember {
            guildId = snowflake("guildId", guildId);
            userId = snowflake("userId", userId);
            if (deleteMessageSeconds < 0 || deleteMessageSeconds > 604_800) {
                throw new IllegalArgumentException(
                        "deleteMessageSeconds must be between 0 and 604800");
            }
            reason = optionalText(reason);
        }
    }

    /**
     * Assigns a role to a guild member.
     *
     * @param guildId numeric guild id
     * @param userId  numeric user id
     * @param roleId  numeric role id
     * @param reason  optional audit-log reason
     */
    record AssignRole(String guildId, String userId, String roleId, String reason)
            implements DiscordOperation {
        public AssignRole {
            guildId = snowflake("guildId", guildId);
            userId = snowflake("userId", userId);
            roleId = snowflake("roleId", roleId);
            reason = optionalText(reason);
        }
    }

    /**
     * Replaces one channel permission overwrite for a role or member.
     *
     * @param channelId  numeric channel id
     * @param targetId   numeric role or member id
     * @param targetType {@code role} or {@code member}
     * @param allow      allowed permission bitfield as an unsigned decimal string
     * @param deny       denied permission bitfield as an unsigned decimal string
     * @param reason     optional audit-log reason
     */
    record SetPermissionOverwrite(String channelId, String targetId, String targetType,
                                  String allow, String deny, String reason)
            implements DiscordOperation {
        public SetPermissionOverwrite {
            channelId = snowflake("channelId", channelId);
            targetId = snowflake("targetId", targetId);
            if (!"role".equals(targetType) && !"member".equals(targetType)) {
                throw new IllegalArgumentException(
                        "'targetType' must be 'role' or 'member'");
            }
            allow = permissionBits("allow", allow);
            deny = permissionBits("deny", deny);
            reason = optionalText(reason);
        }
    }

    /**
     * Creates a voice channel in a guild.
     *
     * @param guildId numeric guild id
     * @param name    channel name
     */
    record CreateVoiceChannel(String guildId, String name) implements DiscordOperation {
        public CreateVoiceChannel {
            guildId = snowflake("guildId", guildId);
            name = text("name", name);
        }
    }

    /**
     * Reads one member of a guild.
     *
     * @param guildId numeric guild id
     * @param userId  numeric user id
     */
    record GetMember(String guildId, String userId) implements DiscordOperation {
        public GetMember {
            guildId = snowflake("guildId", guildId);
            userId = snowflake("userId", userId);
        }
    }

    /**
     * Lists the roles of a guild.
     *
     * @param guildId numeric guild id
     */
    record ListRoles(String guildId) implements DiscordOperation {
        public ListRoles {
            guildId = snowflake("guildId", guildId);
        }
    }

    /**
     * Lists recent audit-log entries of a guild.
     *
     * @param guildId numeric guild id
     * @param limit   maximum entries to return, 1..100
     */
    record ListAuditEntries(String guildId, int limit) implements DiscordOperation {
        public ListAuditEntries {
            guildId = snowflake("guildId", guildId);
            if (limit < 1 || limit > 100) {
                throw new IllegalArgumentException("limit must be between 1 and 100");
            }
        }
    }

    private static String snowflake(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("'" + name + "' must not be blank");
        }
        if (!value.matches("[0-9]+")) {
            throw new IllegalArgumentException(
                    "'" + name + "' must be a numeric Discord id: '" + value + "'");
        }
        if (value.chars().allMatch(character -> character == '0')) {
            throw new IllegalArgumentException("'" + name + "' must be a positive Discord id");
        }
        return value;
    }

    private static String text(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("'" + name + "' must not be blank");
        }
        return value;
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String permissionBits(String name, String value) {
        if (value == null || value.isBlank()) {
            return "0";
        }
        if (!value.matches("[0-9]+")) {
            throw new IllegalArgumentException(
                    "'" + name + "' must be an unsigned decimal permission bitfield");
        }
        try {
            Long.parseUnsignedLong(value);
        } catch (NumberFormatException outOfRange) {
            throw new IllegalArgumentException(
                    "'" + name + "' exceeds a 64-bit permission bitfield");
        }
        return value;
    }
}
