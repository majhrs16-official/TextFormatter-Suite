package me.majhrs16.suite.extension;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.Requirement;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Base class that connects the extension SPI with the suite module lifecycle.
 *
 * <p>An extension JAR becomes an ordinary suite module: it declares a
 * {@code META-INF/services/me.majhrs16.suite.api.runtime.ModuleActivator}
 * entry pointing to its concrete subclass, and {@code ModuleHost} discovers,
 * resolves, starts and stops it with the same contract as any other
 * package.</p>
 *
 * <p>Subclasses implement the {@link Extension} description and lifecycle.
 * {@link #start(ModuleContext)} builds an {@link ExtensionContext} from the
 * module-scoped services and calls {@link Extension#onEnable(ExtensionContext)};
 * {@link #stop()} calls {@link Extension#onDisable()} and releases the
 * extension context even when the callback fails.</p>
 */
public abstract class ExtensionModule implements Extension, ModuleActivator {

    private volatile ModuleDescriptor descriptor;
    private ModuleContext moduleContext;
    private ExtensionContext extensionContext;
    private boolean started;

    @Override
    public final ModuleDescriptor descriptor() {
        ModuleDescriptor current = descriptor;
        if (current == null) {
            current = buildDescriptor();
            descriptor = current;
        }
        return current;
    }

    private ModuleDescriptor buildDescriptor() {
        String id = Objects.requireNonNull(id(), "extension id");
        SemVer version = Objects.requireNonNull(version(), "extension version");
        Set<Capability> provides = new LinkedHashSet<>();
        provides.add(Capability.of(id, version));
        if (providedCapabilities() != null) {
            provides.addAll(providedCapabilities());
        }
        ModuleDescriptor.Builder builder = ModuleDescriptor.builder(id)
                .version(version)
                .contractVersion(Objects.requireNonNull(requiredCoreApi(), "requiredCoreApi"))
                .jvmRange(17, 0);
        for (Capability capability : provides) {
            builder.provide(capability);
        }
        if (dependencies() != null) {
            for (String dependency : dependencies()) {
                builder.require(Requirement.atLeast(dependency, SemVer.of(0, 0, 0)));
            }
        }
        if (requiredCapabilities() != null) {
            for (Capability capability : requiredCapabilities()) {
                builder.require(Requirement.atLeast(capability.name(), capability.version()));
            }
        }
        return builder.build();
    }

    @Override
    public final void start(ModuleContext context) {
        Objects.requireNonNull(context, "context");
        if (started) {
            throw new IllegalStateException("Extension already started: " + id());
        }
        moduleContext = context;
        extensionContext = ExtensionContext.fromModule(context);
        started = true;
        try {
            onEnable(extensionContext);
        } catch (RuntimeException | Error failure) {
            try {
                stop();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public final void stop() throws Exception {
        if (!started) {
            return;
        }
        started = false;
        ExtensionContext context = extensionContext;
        extensionContext = null;
        moduleContext = null;
        Throwable failure = null;
        try {
            onDisable();
        } catch (Throwable error) {
            failure = error;
        } finally {
            if (context != null) {
                context.close();
            }
        }
        if (failure != null) {
            if (failure instanceof Exception exception) {
                throw exception;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure);
        }
    }

    /** @return the module context of the current activation, if any. */
    protected final ModuleContext moduleContext() {
        return moduleContext;
    }
}
