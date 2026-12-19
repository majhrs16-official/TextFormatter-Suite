package me.majhrs16.suite.manager.spi;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * Transport and origin policy for package repositories and their artifacts.
 *
 * <p>Remote repositories and package downloads must use {@code https://}.
 * {@code file://} is accepted only for {@code LOCAL} repositories, and local
 * package URLs must stay inside the configured repository directory.
 * Package URLs served by a remote index must share the HTTP origin (scheme,
 * host and effective port) of the index that advertised them.</p>
 */
public final class RepositoryUrlPolicy {

    private RepositoryUrlPolicy() { }

    public static URI requireRepositoryUrl(RepositoryConfig.RepositoryType type, String rawUrl) {
        Objects.requireNonNull(type, "type");
        URI uri = parseAbsolute(rawUrl, "repository URL");
        String scheme = lower(uri.getScheme());
        if (type == RepositoryConfig.RepositoryType.LOCAL) {
            if (!"file".equals(scheme)) {
                throw new IllegalArgumentException("LOCAL repository requires a file:// URL");
            }
            localPath(rawUrl, "repository URL");
            return uri;
        }
        if (!"https".equals(scheme)) {
            throw new IllegalArgumentException(type + " repository requires an https:// URL");
        }
        requireHost(uri, "repository URL");
        return uri;
    }

    public static void requirePackageUrl(RepositoryConfig repo, URI indexUri, String rawPackageUrl) {
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(indexUri, "indexUri");
        URI pkg = parseAbsolute(rawPackageUrl, "package URL");
        if (repo.type() == RepositoryConfig.RepositoryType.LOCAL) {
            if (!"file".equals(lower(pkg.getScheme()))) {
                throw new IllegalArgumentException("LOCAL package URL must use file://: " + rawPackageUrl);
            }
            Path repoDir = localPath(repo.url(), "repository URL");
            Path packagePath = localPath(rawPackageUrl, "package URL");
            if (!packagePath.startsWith(repoDir)) {
                throw new IllegalArgumentException(
                        "LOCAL package URL escapes repository directory: " + rawPackageUrl);
            }
            return;
        }
        if (!"https".equals(lower(pkg.getScheme()))) {
            throw new IllegalArgumentException("remote package URL must use https://: " + rawPackageUrl);
        }
        requireHost(pkg, "package URL");
        if (!sameOrigin(indexUri, pkg)) {
            throw new IllegalArgumentException(
                    "package URL origin differs from repository index origin: " + rawPackageUrl);
        }
    }

    private static Path localPath(String rawUrl, String label) {
        URI uri = parseAbsolute(rawUrl, label);
        if (!"file".equals(lower(uri.getScheme()))) {
            throw new IllegalArgumentException(label + " must use file://");
        }
        if (uri.getRawAuthority() != null && !uri.getRawAuthority().isEmpty()) {
            throw new IllegalArgumentException(label + " must reference the local filesystem: " + rawUrl);
        }
        try {
            return Path.of(uri).toAbsolutePath().normalize();
        } catch (IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            throw new IllegalArgumentException("Invalid local " + label + ": " + rawUrl, e);
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        return lower(a.getScheme()).equals(lower(b.getScheme()))
                && a.getHost() != null && b.getHost() != null
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equals(lower(uri.getScheme())) ? 443 : -1;
    }

    private static URI parseAbsolute(String rawUrl, String label) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        try {
            URI uri = new URI(rawUrl.trim());
            if (!uri.isAbsolute() || uri.getScheme() == null || uri.getScheme().isBlank()) {
                throw new IllegalArgumentException(label + " must be absolute: " + rawUrl);
            }
            return uri;
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid " + label + ": " + rawUrl, e);
        }
    }

    private static void requireHost(URI uri, String label) {
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(label + " must include a host");
        }
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
