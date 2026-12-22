package me.majhrs16.suite.chattranslator;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.config.ConfigVersionException;
import me.majhrs16.suite.api.spi.Translator;
import me.majhrs16.suite.api.spi.TranslatorManager;
import me.majhrs16.suite.api.spi.TranslatorProvider;
import me.majhrs16.suite.api.spi.TranslationException;
import me.majhrs16.suite.storage.ConfigStorage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/**
 * Carga la configuración de backends de traducción desde las claves lógicas
 * {@code translators/<nombre>} del storage activo del módulo {@code chattranslator}.
 * <p>
 * Descubre proveedores vía {@link ServiceLoader} (SPI) y los registra en un {@link TranslatorManager}.
 * Este componente reemplaza a {@code TranslatorsConfig} del host, moviendo la responsabilidad
 * al módulo dueño (chattranslator).
 * </p>
 */
public final class BackendConfig {

    /**
     * Host-facing registry for the standalone {@link #load(ConfigStorage)} entry point.
     * Module activators pass their providers explicitly and never scan the host
     * classpath.
     */
    private static final class ServiceLoaderRegistry {
        private static final Map<String, TranslatorProvider> INSTANCE = discoverProviders();
    }

    private BackendConfig() {
    }

    /**
     * Construye el manager desde el storage del módulo {@code chattranslator}.
     * Solo se lee la clave lógica {@code translators/*}; las rutas planas no se
     * migran ni se usan como fallback.
     *
     * @param storage storage del módulo
     * @return TranslatorManager poblado con proveedores activos
     */
    public static TranslatorManager load(ConfigStorage storage) {
        return load(storage, ServiceLoaderRegistry.INSTANCE);
    }

    /**
     * Loads the configured backends using providers supplied by the runtime
     * instead of the static {@link ServiceLoader} registry.
     *
     * @param storage   storage del módulo
     * @param providers translator providers visible to the calling module
     * @return populated manager
     */
    public static TranslatorManager load(ConfigStorage storage,
                                         Collection<TranslatorProvider> providers) {
        return load(storage, registryOf(providers));
    }

    private static TranslatorManager load(ConfigStorage storage,
                                          Map<String, TranslatorProvider> registry) {
        List<Provider> providers = readProviders(storage, registry);
        TranslatorManager manager = new TranslatorManager();

        for (Provider p : providers) {
            if (p.active() && p.settings() != null) {
                manager.add(p.settings());
            }
        }
        return manager;
    }

    private static Map<String, TranslatorProvider> registryOf(
            Collection<TranslatorProvider> providers) {
        Map<String, TranslatorProvider> registry = new HashMap<>();
        for (TranslatorProvider provider : providers) {
            registry.putIfAbsent(provider.name(), provider);
        }
        return registry;
    }

    /**
     * Descubre todos los TranslatorProvider implementations via ServiceLoader.
     * Returns a map of provider name -> provider instance.
     */
    private static Map<String, TranslatorProvider> discoverProviders() {
        Map<String, TranslatorProvider> registry = new HashMap<>();
        ServiceLoader<TranslatorProvider> loader = ServiceLoader.load(TranslatorProvider.class);
        for (TranslatorProvider provider : loader) {
            registry.put(provider.name(), provider);
        }
        return registry;
    }

    private static List<Provider> readProviders(ConfigStorage storage,
                                                Map<String, TranslatorProvider> registry) {
        if (!storage.hasDirectory("translators")) {
            return List.of();
        }
        List<Provider> found = new ArrayList<>();
        for (String key : storage.keys("translators")) {
            if (!isDirectTranslator(key)) {
                continue;
            }
            readProvider(storage, key, registry).ifPresent(found::add);
        }
        return orderCanonical(found);
    }

    private static boolean isDirectTranslator(String key) {
        String prefix = "translators/";
        return key.startsWith(prefix)
                && key.indexOf('/', prefix.length()) < 0;
    }

    private static Optional<Provider> readProvider(
            ConfigStorage storage, String key, Map<String, TranslatorProvider> registry) {
        try {
            Map<String, Object> map = storage.read(key).asMap();
            ConfigVersion.require(map, storage.moduleId() + "/" + key);

            String kind = str(map.get("provider"), baseName(key));
            boolean active = bool(map.get("active"), false);

            TranslatorProvider spiProvider = registry.get(kind);
            if (spiProvider == null) {
                // Unknown provider type - skip with warning
                return Optional.empty();
            }

            // Build config map from document (all non-provider/active fields)
            Map<String, Object> config = new HashMap<>();
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                String field = entry.getKey();
                if (!"provider".equals(field) && !"active".equals(field)) {
                    config.put(field, entry.getValue());
                }
            }

            Translator settings = null;
            if (active && spiProvider.validateConfig(config)) {
                try {
                    settings = spiProvider.create(config);
                } catch (TranslationException e) {
                    // Provider creation failed - log and skip
                }
            }

            return Optional.of(new Provider(kind, active, settings));
        } catch (ConfigVersionException e) {
            throw e;
        } catch (RuntimeException e) {
            // Documento malformado o provider desconocido: se ignora ese archivo,
            // el resto de translators/* sigue cargando.
            return Optional.empty();
        }
    }

    /** Deterministic registration: google first, libre second, rest by name. */
    private static List<Provider> orderCanonical(List<Provider> found) {
        return found.stream()
            .sorted((a, b) -> Integer.compare(rank(a.kind()), rank(b.kind())))
            .toList();
    }

    private static int rank(String kind) {
        return "google".equals(kind) ? 0 : "libre".equals(kind) ? 1 : 2;
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static boolean bool(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        if (o instanceof String s) return Boolean.parseBoolean(s);
        return def;
    }

    private static String baseName(String key) {
        int slash = key.lastIndexOf('/');
        return slash < 0 ? key : key.substring(slash + 1);
    }

    private record Provider(String kind, boolean active, Translator settings) {}
}
