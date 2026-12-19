package me.majhrs16.suite.textformatter.template;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.TranslatorManager;
import me.majhrs16.suite.api.spi.TranslationService;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MiniEscapePropertyTest {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN =
        PlainTextComponentSerializer.plainText();

    @Property
    void escapedTextAlwaysRendersAsLiteralPlainText(@ForAll("specialText") String text) {
        Component rendered = MINI_MESSAGE.deserialize(MiniEscape.escape(text));

        assertEquals(text, PLAIN.serialize(rendered));
    }

    @Property
    void regexSpanMatchesLiteralPattern(@ForAll("contentText") String content,
                                        @ForAll("patternText") String pattern) {
        String source = "<regex match=\"" + Pattern.quote(pattern) + "\">"
            + content + "</regex>";

        String rendered = renderer().renderPlain(Template.of(source), context());

        assertEquals(content.contains(pattern) ? content : "", rendered);
    }

    @Property
    void templatesWithoutRegexTagsPreserveTheirSource(@ForAll("plainSource") String source) {
        Template template = Template.of(source);

        assertEquals(source, template.source());
        assertTrue(template.regexSpans().isEmpty());
    }

    @Provide
    Arbitrary<String> specialText() {
        return Arbitraries.strings()
            .withChars('a', 'b', 'c', 'X', 'Y', 'Z', '0', '1', '2', '3', ' ',
                '<', '>', '\\', '{', '}', '[', ']', '(', ')', '#', '@',
                'ñ', 'á', 'é', '\n', '\t')
            .ofMinLength(0)
            .ofMaxLength(80);
    }

    @Provide
    Arbitrary<String> contentText() {
        return Arbitraries.strings()
            .withChars('a', 'b', 'c', 'x', 'y', 'z')
            .ofMinLength(0)
            .ofMaxLength(24);
    }

    @Provide
    Arbitrary<String> patternText() {
        return Arbitraries.strings()
            .withChars('a', 'b', 'c', 'x', 'y', 'z')
            .ofMinLength(1)
            .ofMaxLength(4);
    }

    @Provide
    Arbitrary<String> plainSource() {
        return Arbitraries.strings()
            .withChars('a', 'b', 'c', 'X', 'Y', 'Z', '0', '1', '2', '3', ' ',
                '\\', '{', '}', '[', ']', '(', ')', '#', '@', '%', 'ñ', 'á', 'é')
            .ofMinLength(0)
            .ofMaxLength(120);
    }

    private static TemplateRenderer renderer() {
        return new TemplateRenderer(
            new TranslationService(new TranslatorManager()),
            null,
            logger());
    }

    private static TemplateContext context() {
        return TemplateContext.builder(Actor.unknown("Steve"), Language.EN, Language.EN)
            .content("")
            .translate(false)
            .build();
    }

    private static PluginLogger logger() {
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { }
            @Override public void warn(String message, Object... args) { }
            @Override public void error(String message, Object... args) { }
            @Override public void error(String message, Throwable throwable) { }
            @Override public void debug(String message, Object... args) { }
        };
    }
}
