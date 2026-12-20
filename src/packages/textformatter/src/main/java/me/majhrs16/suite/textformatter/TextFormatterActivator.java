package me.majhrs16.suite.textformatter;

import java.nio.file.Files;
import java.nio.file.Path;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.pipeline.PipelineStage;
import me.majhrs16.suite.api.render.MessageComponentRenderer;
import me.majhrs16.suite.api.spi.MessageRenderer;
import me.majhrs16.suite.api.spi.PlaceholderResolver;
import me.majhrs16.suite.api.spi.TranslationService;
import me.majhrs16.suite.api.sync.HostActionHandler;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.storage.StorageService;

/**
 * Runtime activator of the {@code textformatter} package.
 *
 * <p>Loads its channel catalog from its own configuration directory, composes
 * a {@link TextFormatter} with the translation and placeholder services
 * provided by other packages, and registers the result in the module scope.</p>
 */
public final class TextFormatterActivator implements ModuleActivator {

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("textformatter")
                .version(SemVer.of(1, 0, 0))
                .contractVersion(SemVer.of(1, 0, 0))
                .jvmRange(17, 0)
                .provide(Capability.of("channel-api", SemVer.of(1, 0, 0)))
                .provide(Capability.of("formatter", SemVer.of(1, 0, 0)))
                .provide(Capability.of("stage:format", SemVer.of(1, 0, 0)))
                .build();
    }

    @Override
    public void start(ModuleContext context) throws Exception {
        StorageService storage = context.services().find(StorageService.class)
                .orElseThrow(() -> new IllegalStateException(
                        "servicio storage no disponible; no se puede cargar textformatter"));
        Path channelsDir = context.configDir().resolve("channels");
        Files.createDirectories(channelsDir);

        ChannelConfig.LoadResult<ChannelRegistry> loaded =
                ChannelConfig.load(storage.module("textformatter"));
        for (String error : loaded.errors()) {
            context.logger().warn(error);
        }

        TranslationService translation = context.services().find(TranslationService.class)
                .orElseGet(TextFormatters::emptyTranslation);
        PlaceholderResolver placeholders = context.services()
                .find(PlaceholderResolver.class)
                .orElse(null);

        TextFormatter formatter = TextFormatters.create(
                loaded.config(), translation, placeholders, context.logger());
        context.services().register(TextFormatter.class, formatter);
        context.services().register(PipelineStage.class, new FormatStage(formatter));
        TextFormatterMessageRenderer renderer = new TextFormatterMessageRenderer(formatter);
        context.services().register(MessageRenderer.class, renderer);
        context.services().register(MessageComponentRenderer.class, renderer);
        context.services().register(ChannelRegistry.class, loaded.config());
        context.services().register(HostActionHandler.class, new ChannelSetHandler());
        context.logger().info("TextFormatter ready with " + loaded.config().paths().size() + " channels");
    }

    @Override
    public void stop() {
        // The module scope releases services and resources.
    }
}
