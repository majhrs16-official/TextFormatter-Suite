package me.majhrs16.suite.textformatter;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.textformatter.template.Template;
import me.majhrs16.suite.textformatter.template.TemplateContext;
import me.majhrs16.suite.textformatter.template.TemplateRenderer;

import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * The rendering contract of the TextFormatter module.
 *
 * <p>Any consumer (iFlow, a platform adapter, a sync bridge) obtains an
 * instance through {@link java.util.ServiceLoader} and uses it to turn an
 * atomic {@link Message} into Adventure components: the {@link ChannelRegistry}
 * selects the tail (formats/tooltips/sounds/languages/permissions) and the
 * {@link TemplateRenderer} does the actual MiniMessage rendering.</p>
 */
public interface TextFormatter {

    /** @return the immutable channel catalog bound to this instance. */
    ChannelRegistry channels();

    /** @return the template renderer bound to this instance. */
    TemplateRenderer renderer();

    /**
     * Applies a channel tail onto a message and renders its {@code messages}
     * formats for the given recipient context.
     *
     * <p>Single-output consumers use this method; the pipeline uses
     * {@link #formatAll(Message, TemplateContext)} so every {@code Formats}
     * entry becomes its own delivery.</p>
     */
    Component format(Message message, TemplateContext context);

    /**
     * Renders every entry of the merged {@code messages} formats in order.
     *
     * <p>The default preserves single-message implementations. Implementations
     * that support multiple entries must return at least one component and keep
     * the declared order.</p>
     */
    default List<Component> formatAll(Message message, TemplateContext context) {
        return List.of(format(message, context));
    }

    /**
     * Applies a channel tail onto a message and renders its {@code tooltips}
     * formats for the given recipient context.
     */
    Component formatTooltip(Message message, TemplateContext context);

    /**
     * Renders a raw authored template without a channel (e.g. banner, rule
     * output) for the given recipient context.
     */
    Component render(Template template, TemplateContext context);

    /** The tail formats of a channel, applied over the message's own formats. */
    Channel tail(Message message, String channelPath);
}