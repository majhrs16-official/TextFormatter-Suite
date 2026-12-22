package me.majhrs16.suite.iflow;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.IflowBackend;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.Router;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.spi.PlaceholderResolver;
import me.majhrs16.suite.api.spi.TranslationService;
import me.majhrs16.suite.storage.StorageService;

/**
 * Runtime activator of the legacy {@code iflow-firewall} package.
 *
 * <p>Builds the SpEL firewall from the optional {@code ChannelRegistry}
 * service, loads {@code rules.yml} from the package configuration directory
 * and publishes the router. When {@code textformatter} is absent the engine
 * uses the neutral empty registry instead of blocking activation. The router
 * owns a rate limiter, so it is tracked as a module resource.</p>
 */
public final class IflowFirewallActivator implements ModuleActivator {

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("iflow-firewall")
                .version(SemVer.of(1, 0, 0))
                .contractVersion(SemVer.of(1, 0, 0))
                .jvmRange(17, 0)
                .provide(Capability.of("router", SemVer.of(1, 0, 0)))
                .build();
    }

    @Override
    public void start(ModuleContext context) {
        ChannelRegistry channels = context.services().find(ChannelRegistry.class)
                .orElseGet(() -> {
                    context.logger().warn("iflow-firewall: no channel catalog; using the neutral empty registry");
                    return ChannelRegistry.empty();
                });
        PermissionChecker permissions = context.services().find(PermissionChecker.class)
                .orElse(PermissionChecker.ALLOW_ALL);
        PlaceholderResolver placeholders = context.services()
                .find(PlaceholderResolver.class)
                .orElse(null);
        TranslationService translation = context.services()
                .find(TranslationService.class)
                .orElse(null);

        RuleExpressionEvaluator evaluator =
                new RuleExpressionEvaluator(placeholders, translation, context.logger());
        DefaultRouter router = new DefaultRouter(channels, permissions, evaluator);
        StorageService storage = context.services().find(StorageService.class)
                .orElseThrow(() -> new IllegalStateException(
                        "iflow-firewall: StorageService is not available in the module context"));
        router.setRules(RuleConfigLoader.loadRules(
                storage.module("iflow-firewall"), context.logger()));

        context.services().register(Router.class, router);
        context.services().register(DefaultRouter.class, router);
        context.services().register(IflowBackend.class, new IflowBackend() {
            @Override
            public String name() {
                return "iflow-firewall";
            }

            @Override
            public Router router() {
                return router;
            }

            @Override
            public boolean isAvailable() {
                return true;
            }
        });
        context.resources().track(router);
        context.logger().info("iFlow firewall engine ready with "
                + router.rules().size() + " rules");
    }

    @Override
    public void stop() {
        // The module scope closes the tracked DefaultRouter.
    }
}
