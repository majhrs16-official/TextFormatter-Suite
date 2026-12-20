package me.majhrs16.suite.api.discord;

/**
 * Inbound Discord message translated by an adapter.
 *
 * @param author    display name of the author
 * @param content   plain message content
 * @param channelId Discord channel id
 * @param messageId remote Discord message id, or {@code null} when the adapter
 *                  cannot provide one
 */
public record DiscordMessage(String author, String content, long channelId,
                             String messageId) {

    public DiscordMessage(String author, String content, long channelId) {
        this(author, content, channelId, null);
    }
}
