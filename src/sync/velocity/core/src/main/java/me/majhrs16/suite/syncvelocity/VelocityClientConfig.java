package me.majhrs16.suite.syncvelocity;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Strict configuration of the backend role ({@code config/sync-velocity-client}).
 */
public record VelocityClientConfig(
        VelocitySecurityConfig security,
        int protocolMinVersion,
        int protocolMaxVersion,
        VelocityRetryPolicy retry,
        Duration dedupWindow,
        int dedupMaxEntries,
        Duration resultsWindow,
        int resultsMaxEntries,
        int inboundCapacity,
        int outboundCapacity,
        int deliveryCapacity,
        int deliveryWorkers) {

    public static VelocityClientConfig loadFromConfigDir(Path configDir)
            throws VelocityConfigException {
        if (configDir == null) {
            throw new VelocityConfigException("config directory is required");
        }
        return load(configDir.resolve("config.yml"));
    }

    public static VelocityClientConfig load(Path file) throws VelocityConfigException {
        Map<String, Object> root = VelocityConfigSupport.readRoot(file);
        Map<String, Object> fields = VelocityConfigSupport.fields(root,
            Set.of("config-version", "security", "protocol", "retry", "dedup",
                "results", "queues"), "root");

        VelocitySecurityConfig security = VelocitySecurityConfig.parse(
            VelocityConfigSupport.value(fields, "security", "root"), "security");

        Map<String, Object> protocol = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "protocol", "root"),
            Set.of("min-version", "max-version"), "protocol");
        int minVersion = VelocityConfigSupport.positiveInt(protocol, "min-version", "protocol");
        int maxVersion = VelocityConfigSupport.positiveInt(protocol, "max-version", "protocol");
        if (minVersion > maxVersion) {
            throw new VelocityConfigException("protocol.min-version must be <= max-version");
        }
        if (minVersion > VelocityFrameCodec.VERSION || maxVersion < VelocityFrameCodec.VERSION) {
            throw new VelocityConfigException(
                "protocol range must include version " + VelocityFrameCodec.VERSION);
        }

        VelocityRetryPolicy retry = VelocityProxyConfig.parseRetry(
            VelocityConfigSupport.value(fields, "retry", "root"), "retry");

        Map<String, Object> dedup = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "dedup", "root"),
            Set.of("window", "max-entries"), "dedup");
        Duration dedupWindow = VelocityConfigSupport.duration(dedup, "window", "dedup");
        int dedupMaxEntries = VelocityConfigSupport.positiveInt(
            dedup, "max-entries", "dedup");

        Map<String, Object> results = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "results", "root"),
            Set.of("window", "max-entries"), "results");
        Duration resultsWindow = VelocityConfigSupport.duration(results, "window", "results");
        int resultsMaxEntries = VelocityConfigSupport.positiveInt(
            results, "max-entries", "results");

        Map<String, Object> queues = VelocityConfigSupport.fields(
            VelocityConfigSupport.value(fields, "queues", "root"),
            Set.of("inbound-capacity", "outbound-capacity", "delivery-capacity",
                "delivery-workers"), "queues");
        int inboundCapacity = VelocityConfigSupport.positiveInt(
            queues, "inbound-capacity", "queues");
        int outboundCapacity = VelocityConfigSupport.positiveInt(
            queues, "outbound-capacity", "queues");
        int deliveryCapacity = VelocityConfigSupport.positiveInt(
            queues, "delivery-capacity", "queues");
        int deliveryWorkers = VelocityConfigSupport.positiveInt(
            queues, "delivery-workers", "queues");

        long dedupMillis = VelocityConfigSupport.positiveMillis(dedupWindow, "dedup.window");
        long resultsMillis = VelocityConfigSupport.positiveMillis(resultsWindow, "results.window");
        VelocityProxyConfig.requireWindowMargin(dedupMillis, retry.windowMillis(), "dedup.window");
        VelocityProxyConfig.requireWindowMargin(resultsMillis, retry.windowMillis(),
            "results.window");

        return new VelocityClientConfig(security, minVersion, maxVersion, retry,
            dedupWindow, dedupMaxEntries, resultsWindow, resultsMaxEntries,
            inboundCapacity, outboundCapacity, deliveryCapacity, deliveryWorkers);
    }
}
