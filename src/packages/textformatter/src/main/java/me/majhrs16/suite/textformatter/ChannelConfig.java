package me.majhrs16.suite.textformatter;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.message.Formats;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.SoundSpec;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Carga la configuración de canales desde el storage del módulo {@code textformatter}.
 * <p>
 * Las claves lógicas {@code channels/<canal>} se resuelven mediante el backend activo;
 * este componente no conoce YAML, JSON ni la extensión del archivo.
 * </p>
 */
public final class ChannelConfig {

    private ChannelConfig() {
    }

    /**
     * Resultado de la carga de configuración de canales.
     */
    public static final class LoadResult<T> {
        private final T config;
        private final List<String> errors;

        public LoadResult(T config, List<String> errors) {
            this.config = config;
            this.errors = List.copyOf(errors);
        }

        public T config() {
            return config;
        }

        public List<String> errors() {
            return errors;
        }

        public boolean isValid() {
            return errors.isEmpty();
        }
    }

    /**
     * Carga el registro de canales usando el módulo {@code textformatter}.
     *
     * @param service servicio de storage activo
     * @return LoadResult con ChannelRegistry y errores
     */
    public static LoadResult<ChannelRegistry> load(StorageService service) {
        return load(service.module("textformatter"));
    }

    /** @return la ruta canónica del directorio de canales. */
    public static Path resolveChannelsDir(Path dir) {
        return dir.resolve("config").resolve("textformatter").resolve("channels");
    }

    /**
     * Carga el registro de canales desde el storage de un módulo.
     *
     * @param storage storage del módulo propietario
     * @return LoadResult con ChannelRegistry y errores
     */
    public static LoadResult<ChannelRegistry> load(ConfigStorage storage) {
        ChannelRegistry.Builder builder = ChannelRegistry.builder();
        var errors = new ArrayList<String>();

        if (!storage.hasDirectory("channels")) {
            errors.add("directorio de canales no encontrado: "
                    + storage.moduleId() + "/channels; registro vacío");
            return new LoadResult<>(builder.build(), errors);
        }

        try {
            for (String key : storage.keys("channels")) {
                try {
                    Channel channel = readChannel(storage, key);
                    builder.register(channel);
                } catch (RuntimeException e) {
                    errors.add("Error cargando canal " + key + ": " + e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            errors.add("Error listando directorio de canales: " + e.getMessage());
        }

        return new LoadResult<>(builder.build(), errors);
    }

    private static Channel readChannel(ConfigStorage storage, String key) {
        Map<String, Object> map = storage.read(key).asMap();
        ConfigVersion.require(map, key);

        String configuredName = str(map.get("name"), null);
        String name = configuredName == null || configuredName.isBlank()
            ? fileName(key)
            : configuredName.trim();
        // null/vacío = ACCEPT en Channel; una cadena en blanco haría fallar todo chequeo.
        String permission = permissionOf(map.get("permission"));
        String sendPermission = permissionOf(map.get("send-permission"));
        String receivePermission = permissionOf(map.get("receive-permission"));
        Channel.Type type = typeOf(map.get("type"));

        boolean showSender = bool(map.get("show-sender"), true);
        int rateLimit = intOf(map.get("rate-limit-per-second"), 0);
        String langSource = str(map.get("lang-source"), "auto");
        String langTarget = str(map.get("lang-target"), "auto");

        // Las plantillas de canal viven en el array de formatos, no en los textos:
        // Formats.format(i) es lo que DefaultTextFormatter consume.
        Formats messages = readFormats(map.get("messages"));
        Formats tooltips = readFormats(map.get("tooltips"));

        // Cargar sounds
        List<SoundSpec> sounds = new ArrayList<>();
        Object soundsObj = map.get("sounds");
        if (soundsObj instanceof java.util.List) {
            for (Object o : (java.util.List<?>) soundsObj) {
                if (o instanceof String) {
                    sounds.add(new SoundSpec((String) o, 1.0f, 1.0f));
                } else if (o instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> soundMap = (Map<String, Object>) o;
                    String soundName = str(soundMap.get("name"), "");
                    if (!soundName.isBlank()) {
                        sounds.add(new SoundSpec(soundName,
                            floatOf(soundMap.get("volume"), 1.0f),
                            floatOf(soundMap.get("pitch"), 1.0f)));
                    }
                }
            }
        }

        Channel.Builder builder = Channel.builder(name)
            .permission(permission)
            .sendPermission(sendPermission)
            .receivePermission(receivePermission)
            .type(type)
            .showSender(showSender)
            .rateLimitPerSecond(rateLimit)
            .langSource(Language.of(langSource).orElse(Language.AUTO))
            .langTarget(Language.of(langTarget).orElse(Language.AUTO))
            .messages(messages)
            .tooltips(tooltips)
            .sounds(sounds);

        return builder.build();
    }

    private static Formats readFormats(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return Formats.empty();
        }
        List<String> templates = new ArrayList<>();
        for (Object o : list) {
            if (o != null) templates.add(String.valueOf(o));
        }
        return templates.isEmpty()
            ? Formats.empty()
            : new Formats(new String[0], templates.toArray(new String[0]));
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static Channel.Type typeOf(Object o) {
        String value = str(o, null);
        if (value == null || value.isBlank()) {
            return Channel.Type.CHAT;
        }
        try {
            return Channel.Type.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return Channel.Type.CHAT;
        }
    }

    /** Permiso ausente o en blanco equivale a ACCEPT ({@code null}). */
    private static String permissionOf(Object o) {
        String value = str(o, null);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static int intOf(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    private static float floatOf(Object o, float def) {
        if (o instanceof Number n) return n.floatValue();
        if (o instanceof String s) {
            try {
                return Float.parseFloat(s.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    private static boolean bool(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        if (o instanceof String s) return Boolean.parseBoolean(s);
        return def;
    }

    private static String fileName(String key) {
        int slash = key.lastIndexOf('/');
        return slash >= 0 ? key.substring(slash + 1) : key;
    }
}