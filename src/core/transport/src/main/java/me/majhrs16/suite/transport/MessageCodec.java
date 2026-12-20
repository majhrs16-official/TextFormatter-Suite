package me.majhrs16.suite.transport;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Channel;
import me.majhrs16.suite.api.message.ColorMode;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Formats;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Unified JSON codec for {@link Message} used by all sync edges (HTTP, TCP, UDP, Discord, Telegram).
 *
 * <p>This codec carries ALL fields needed to re-enter the engine pipeline on the receiving side.
 * It is fully lossless for cross-server synchronization.</p>
 */
public final class MessageCodec {

    private MessageCodec() {
    }

    // JSON field names (constants for consistency)
    private static final String F_ID = "id";
    private static final String F_TYPE = "type";
    private static final String F_CHANNEL = "channel";
    private static final String F_SENDER = "sender";
    private static final String F_DIRECTION = "direction";
    private static final String F_DIRECTION_CHANNEL = "directionChannel";
    private static final String F_DIRECTION_QUALIFIER = "directionQualifier";
    private static final String F_EXPLICIT_RECIPIENTS = "explicitRecipients";
    private static final String F_LANG_SOURCE = "langSource";
    private static final String F_LANG_TARGET = "langTarget";
    private static final String F_TRANSLATE = "translate";
    private static final String F_CANCELLED = "cancelled";
    private static final String F_TEXTS = "texts";
    private static final String F_FORMATS = "formats";
    private static final String F_SOUNDS = "sounds";
    private static final String F_TOOLTIPS = "tooltips";
    private static final String F_TOOLTIP_FORMATS = "tooltipFormats";
    private static final String F_COLOR_MODE = "colorMode";
    private static final String F_FORMAT_PAPI = "formatPapi";
    private static final String F_SHOW = "show";
    private static final String F_SLEEP_MILLIS = "sleepMillis";
    private static final String F_RESOLVED_SOURCE_LANG = "resolvedSourceLang";

    /**
     * Encodes a {@link Message} to a JSON object.
     *
     * @param message the message to encode
     * @return JSON object with all wire fields
     */
    public static JSONObject toJson(Message message) {
        JSONObject json = new JSONObject();
        json.put(F_ID, message.id().toString());
        json.put(F_TYPE, message.type().name());
        json.put(F_CHANNEL, message.channel() == null ? "chat" : message.channel());

        // Sender
        json.put(F_SENDER, encodeActor(message.sender()));

        // Direction (full semantics, including channel and qualifier)
        Direction dir = message.direction();
        json.put(F_DIRECTION, dir.kind().name());
        json.put(F_DIRECTION_CHANNEL, dir.channel().name());
        if (dir.qualifier() != null) {
            json.put(F_DIRECTION_QUALIFIER, dir.qualifier());
        }
        if (dir.recipients() != null && dir.recipients().length > 0) {
            JSONArray recipients = new JSONArray();
            for (Actor r : dir.recipients()) {
                recipients.put(encodeActor(r));
            }
            json.put(F_EXPLICIT_RECIPIENTS, recipients);
        }

        json.put(F_LANG_SOURCE, message.langSource().code());
        json.put(F_LANG_TARGET, message.langTarget().code());
        json.put(F_TRANSLATE, message.shouldTranslate());
        json.put(F_CANCELLED, message.isCancelled());

        // Texts and their parallel format templates (both preserved, even when
        // lengths differ or either side is empty).
        json.put(F_TEXTS, stringArray(message.texts()));
        json.put(F_FORMATS, stringArray(message.messages().formats()));

        // Sounds (stored as sound names in Message)
        if (message.sounds() != null && message.sounds().length > 0) {
            JSONArray sounds = new JSONArray();
            for (String soundName : message.sounds()) {
                sounds.put(soundName);
            }
            json.put(F_SOUNDS, sounds);
        }

        // Tooltips preserve both texts and format templates.
        if (message.toolTips() != null && !message.toolTips().isEmpty()) {
            json.put(F_TOOLTIPS, stringArray(message.toolTips().texts()));
            json.put(F_TOOLTIP_FORMATS, stringArray(message.toolTips().formats()));
        }

        // Color mode
        json.put(F_COLOR_MODE, message.colorMode().name());

        // Format PAPI
        json.put(F_FORMAT_PAPI, message.formatPapi());

        // Show
        json.put(F_SHOW, message.isShown());

        // Sleep millis
        json.put(F_SLEEP_MILLIS, message.sleepMillis());

        // Resolved source language
        if (message.resolvedSourceLanguage() != null) {
            json.put(F_RESOLVED_SOURCE_LANG, message.resolvedSourceLanguage().code());
        }

        return json;
    }

    /**
     * Serializes a {@link Message} to a compact JSON string.
     *
     * @param message the message to encode
     * @return compact JSON string
     */
    public static String toJsonString(Message message) {
        return toJson(message).toString();
    }

    /**
     * Decodes a {@link Message} from a JSON string.
     *
     * @param raw JSON string
     * @return decoded message
     */
    public static Message fromJson(String raw) {
        JSONObject json = new JSONObject(raw);
        UUID id = json.has(F_ID) && !json.isNull(F_ID)
            ? UUID.fromString(json.getString(F_ID))
            : UUID.randomUUID();

        // Sender
        JSONObject senderJson = json.optJSONObject(F_SENDER);
        Actor sender = senderJson == null
            ? Actor.unknown("REMOTE")
            : decodeActor(senderJson, "REMOTE");

        // Direction (full semantics)
        String direction = json.optString(F_DIRECTION, "OTHERS");
        Direction.Kind kind = Direction.Kind.valueOf(direction);
        String qualifier = json.optString(F_DIRECTION_QUALIFIER, null);
        Channel directionChannel = json.has(F_DIRECTION_CHANNEL)
            ? Channel.valueOf(json.getString(F_DIRECTION_CHANNEL))
            : defaultChannel(kind);

        Actor[] explicitRecipients = new Actor[0];
        if (json.has(F_EXPLICIT_RECIPIENTS)) {
            JSONArray recipientsJson = json.getJSONArray(F_EXPLICIT_RECIPIENTS);
            explicitRecipients = new Actor[recipientsJson.length()];
            for (int i = 0; i < recipientsJson.length(); i++) {
                explicitRecipients[i] = decodeActor(
                    recipientsJson.getJSONObject(i), "REMOTE");
            }
        }

        Direction dir = switch (kind) {
            case INITIATOR -> Direction.initiator();
            case ALL -> Direction.all();
            case CONSOLE -> Direction.console();
            case SPECIFIC -> Direction.specific(directionChannel, explicitRecipients);
            case PERMISSION -> Direction.permission(qualifier);
            case WORLD -> Direction.world(qualifier);
            case RADIUS -> Direction.radius(qualifier == null ? 0 : Double.parseDouble(qualifier));
            default -> Direction.others();
        };
        if (kind != Direction.Kind.SPECIFIC) {
            dir = dir.channel(directionChannel);
        }

        // Texts and format templates (preserve both arrays independently)
        String[] textArray = readNullableStringArray(json, F_TEXTS);
        String[] formatArray = readNullableStringArray(json, F_FORMATS);
        Formats formats = new Formats(
            textArray == null ? new String[0] : textArray,
            formatArray == null ? new String[0] : formatArray);

        // Sounds
        String[] sounds = new String[0];
        if (json.has(F_SOUNDS)) {
            JSONArray soundsJson = json.getJSONArray(F_SOUNDS);
            sounds = new String[soundsJson.length()];
            for (int i = 0; i < soundsJson.length(); i++) {
                sounds[i] = soundsJson.getString(i);
            }
        }

        // Tooltips preserve texts and format templates independently
        Formats tooltips = Formats.empty();
        if (json.has(F_TOOLTIPS)) {
            String[] tipTexts = readNullableStringArray(json, F_TOOLTIPS);
            String[] tipFormats = readNullableStringArray(json, F_TOOLTIP_FORMATS);
            tooltips = new Formats(
                tipTexts == null ? new String[0] : tipTexts,
                tipFormats == null ? new String[0] : tipFormats);
        }

        // Color mode
        ColorMode colorMode = ColorMode.valueOf(json.optString(F_COLOR_MODE, "BY_PERMISSION"));

        // Format PAPI
        boolean formatPapi = json.optBoolean(F_FORMAT_PAPI, false);

        // Show
        boolean show = json.optBoolean(F_SHOW, true);

        // Sleep millis
        long sleepMillis = json.optLong(F_SLEEP_MILLIS, 0);

        // Resolved source language
        Language resolvedSourceLang = null;
        if (json.has(F_RESOLVED_SOURCE_LANG)) {
            resolvedSourceLang = Language.of(json.getString(F_RESOLVED_SOURCE_LANG)).orElse(null);
        }

        Language source = Language.of(json.optString(F_LANG_SOURCE, "auto")).orElse(Language.AUTO);
        Language target = Language.of(json.optString(F_LANG_TARGET, "auto")).orElse(Language.AUTO);

        return Message.builder()
            .id(id)
            .type(MessageType.valueOf(json.optString(F_TYPE, "CHAT")))
            .sender(sender)
            .direction(dir)
            .messages(formats)
            .channel(json.optString(F_CHANNEL, "chat"))
            .langSource(source)
            .langTarget(target)
            .translate(json.optBoolean(F_TRANSLATE, true))
            .cancelled(json.optBoolean(F_CANCELLED, false))
            .sounds(sounds)
            .toolTips(tooltips)
            .colorMode(colorMode)
            .formatPapi(formatPapi)
            .show(show)
            .sleepMillis(sleepMillis)
            .resolvedSourceLanguage(resolvedSourceLang)
            .build();
    }

    /**
     * Decodes a {@link Message} from a JSON string (string variant).
     *
     * @param raw JSON string
     * @return decoded message
     */
    public static Message fromJsonString(String raw) {
        return fromJson(raw);
    }

    /**
     * Decodes a {@link Message} from a {@link JSONObject}.
     *
     * @param json JSON object
     * @return decoded message
     */
    public static Message fromJson(JSONObject json) {
        return fromJson(json.toString());
    }

    private static JSONObject encodeActor(Actor actor) {
        JSONObject encoded = new JSONObject();
        encoded.put("name", actor.name());
        encoded.put("uuid", actor.uuid() == null ? "" : actor.uuid().toString());
        encoded.put("kind", actor.kind().name());
        if (actor.language() != null) {
            encoded.put("lang", actor.language().code());
        }
        return encoded;
    }

    private static Actor decodeActor(JSONObject json, String defaultName) {
        UUID uuid = json.optString("uuid", "").isEmpty()
            ? null : UUID.fromString(json.getString("uuid"));
        Language language = null;
        if (json.has("lang") && !json.isNull("lang")) {
            String code = json.getString("lang");
            language = Language.of(code).orElseThrow(
                () -> new IllegalArgumentException("unknown actor language: " + code));
        }
        return new Actor(
            uuid,
            json.optString("name", defaultName),
            Actor.ActorKind.valueOf(json.optString("kind", "UNKNOWN")),
            language,
            null);
    }

    private static Channel defaultChannel(Direction.Kind kind) {
        return kind == Direction.Kind.CONSOLE ? Channel.CONSOLE : Channel.CHAT;
    }

    private static JSONArray stringArray(String[] values) {
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value == null ? JSONObject.NULL : value);
        }
        return array;
    }

    private static String[] readNullableStringArray(JSONObject json, String field) {
        if (!json.has(field) || json.isNull(field)) {
            return null;
        }
        JSONArray array = json.getJSONArray(field);
        String[] values = new String[array.length()];
        for (int i = 0; i < array.length(); i++) {
            values[i] = array.isNull(i) ? null : array.getString(i);
        }
        return values;
    }
}