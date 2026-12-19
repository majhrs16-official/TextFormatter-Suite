package me.majhrs16.suite.manager.spi;

import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.LoaderOptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Parser for repo.yml configuration file.
 */
public final class RepoConfigParser {

    private RepoConfigParser() {}

    /**
     * Parses repo.yml from the given path.
     */
    public static List<RepositoryConfig> parse(Path repoYml) throws IOException, ParseException {
        if (!Files.exists(repoYml)) {
            return List.of();
        }

        String content = Files.readString(repoYml);
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) yaml.load(content);
        
        if (root == null || !root.containsKey("repositories")) {
            return List.of();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> repos = (List<Map<String, Object>>) root.get("repositories");
        
        List<RepositoryConfig> configs = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        Set<String> seenUrls = new HashSet<>();
        
        for (int i = 0; i < repos.size(); i++) {
            Map<String, Object> repo = repos.get(i);
            RepositoryConfig config = parseRepository(repo, i);
            
            // Check for duplicate names
            if (!seenNames.add(config.name())) {
                throw new ParseException("Duplicate repository name: " + config.name());
            }
            
            // Check for duplicate URLs
            String normalizedUrl = normalizeUrl(config.url());
            if (!seenUrls.add(normalizedUrl)) {
                throw new ParseException("Duplicate repository URL: " + config.url());
            }
            
            configs.add(config);
        }

        // Sort by priority (lower = higher priority)
        configs.sort(Comparator.comparingInt(RepositoryConfig::priority));
        return configs;
    }

    private static RepositoryConfig parseRepository(Map<String, Object> repo, int index) throws ParseException {
        String name = getString(repo, "name", "repo-" + index);
        if (name.isBlank()) {
            throw new ParseException("Repository at index " + index + ": name cannot be blank");
        }
        
        String url = getString(repo, "url", "");
        if (url.isBlank()) {
            throw new ParseException("Repository " + name + ": missing required 'url' field");
        }
        
        String typeStr = getString(repo, "type", "github").toLowerCase();
        RepositoryConfig.RepositoryType type;
        try {
            type = RepositoryConfig.RepositoryType.valueOf(typeStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ParseException("Repository " + name + ": invalid type '" + typeStr + "' (expected: github, local, http)");
        }

        try {
            RepositoryUrlPolicy.requireRepositoryUrl(type, url);
        } catch (IllegalArgumentException e) {
            throw new ParseException("Repository " + name + ": " + e.getMessage());
        }

        boolean enabled = getBoolean(repo, "enabled", true);
        int priority = getInt(repo, "priority", 100);
        
        // Validate priority range
        if (priority < 0 || priority > 1000) {
            throw new ParseException("Repository " + name + ": priority must be between 0 and 1000");
        }

        @SuppressWarnings("unchecked")
        Map<String, String> options = (Map<String, String>) repo.getOrDefault("options", Map.of());
        
        // Validate options based on repository type
        validateOptions(name, type, options);

        return new RepositoryConfig(name, url, type, enabled, priority, options);
    }

    private static String normalizeUrl(String url) {
        try {
            java.net.URI u = RepositoryUrlPolicy.requireRepositoryUrl(
                    RepositoryConfig.RepositoryType.HTTP, url);
            return u.normalize().toString();
        } catch (IllegalArgumentException e) {
            // Local repositories are normalized by their file path.
            try {
                java.net.URI u = RepositoryUrlPolicy.requireRepositoryUrl(
                        RepositoryConfig.RepositoryType.LOCAL, url);
                return u.normalize().toString();
            } catch (IllegalArgumentException ignored) {
                return url;
            }
        }
    }

    private static void validateOptions(String name, RepositoryConfig.RepositoryType type, Map<String, String> options) throws ParseException {
        switch (type) {
            case GITHUB -> {
                // GitHub repos can have 'channel' option
                if (options.containsKey("channel")) {
                    String channel = options.get("channel");
                    if (channel.isBlank()) {
                        throw new ParseException("Repository " + name + ": channel option cannot be blank");
                    }
                }
            }
            case LOCAL -> {
                // Local repos should have file:// URLs
                if (!options.isEmpty()) {
                    throw new ParseException("Repository " + name + ": local repositories do not support options");
                }
            }
            case HTTP -> {
                // HTTP repos can have auth options
                if (options.containsKey("username") && options.get("username").isBlank()) {
                    throw new ParseException("Repository " + name + ": username option cannot be blank");
                }
                if (options.containsKey("password") && options.get("password").isBlank()) {
                    throw new ParseException("Repository " + name + ": password option cannot be blank");
                }
            }
        }
    }

    private static String getString(Map<String, Object> map, String key, String defaultValue) {
        Object value = map.get(key);
        return value != null ? value.toString() : defaultValue;
    }

    private static boolean getBoolean(Map<String, Object> map, String key, boolean defaultValue) {
        Object value = map.get(key);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof String) return Boolean.parseBoolean((String) value);
        return defaultValue;
    }

    private static int getInt(Map<String, Object> map, String key, int defaultValue) {
        Object value = map.get(key);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try {
                return Integer.parseInt((String) value);
            } catch (NumberFormatException ignored) {}
        }
        return defaultValue;
    }

    /**
     * Serializes repository configs to repo.yml format.
     */
    public static String serialize(List<RepositoryConfig> configs) {
        StringBuilder sb = new StringBuilder();
        sb.append("# TextFormatter Suite Repository Configuration\n");
        sb.append("# Generated automatically - do not edit manually\n\n");
        sb.append("repositories:\n");
        for (RepositoryConfig config : configs) {
            sb.append("  - name: \"").append(config.name()).append("\"\n");
            sb.append("    url: \"").append(config.url()).append("\"\n");
            sb.append("    type: ").append(config.type().name().toLowerCase()).append("\n");
            sb.append("    enabled: ").append(config.enabled()).append("\n");
            sb.append("    priority: ").append(config.priority()).append("\n");
            if (!config.options().isEmpty()) {
                sb.append("    options:\n");
                for (Map.Entry<String, String> opt : config.options().entrySet()) {
                    sb.append("      ").append(opt.getKey()).append(": \"").append(opt.getValue()).append("\"\n");
                }
            }
        }
        return sb.toString();
    }

    public static class ParseException extends Exception {
        public ParseException(String message) {
            super(message);
        }
    }
}