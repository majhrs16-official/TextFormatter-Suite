package me.majhrs16.suite.messages;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MessagesCatalogPropertyTest {

    private final MessagesCatalog catalog = MessagesCatalog.getInstance();

    @Property
    void substituteReplacesEachTemplatePlaceholderWithItsArgument(
            @ForAll("plainText") String before,
            @ForAll("plainText") String middle,
            @ForAll("plainText") String after,
            @ForAll("plainText") String first,
            @ForAll("plainText") String second) {
        String template = before + "{}" + middle + "{}" + after;

        assertEquals(
            before + first + middle + second + after,
            MessagesCatalog.substitute(template, first, second));
    }

    @Property
    void substituteKeepsPlaceholdersWithoutArguments(
            @ForAll("plainText") String before,
            @ForAll("plainText") String middle,
            @ForAll("plainText") String after,
            @ForAll("plainText") String first) {
        String template = before + "{}" + middle + "{}" + after;

        assertEquals(
            before + first + middle + "{}" + after,
            MessagesCatalog.substitute(template, first));
    }

    @Property
    void unknownKeyAlwaysFallsBackToTheKey(
            @ForAll("plainText") String suffix,
            @ForAll("locales") Locale locale) {
        String key = "fuzz.unknown." + suffix;

        assertEquals(key, catalog.format(locale, key));
        assertEquals(key, catalog.format(locale, key, "argument"));
    }

    @Provide
    Arbitrary<String> plainText() {
        return Arbitraries.strings()
            .withChars('a', 'b', 'c', 'X', 'Y', 'Z', '0', '1', '2', '3', ' ',
                '_', '-', '.', ':', 'ñ', 'á', 'é')
            .ofMinLength(0)
            .ofMaxLength(40);
    }

    @Provide
    Arbitrary<Locale> locales() {
        return Arbitraries.of(
            Locale.ROOT,
            Locale.ENGLISH,
            Locale.forLanguageTag("es"),
            Locale.FRANCE,
            Locale.JAPAN
        );
    }
}
