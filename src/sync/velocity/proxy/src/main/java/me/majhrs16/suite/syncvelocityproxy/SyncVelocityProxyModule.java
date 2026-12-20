package me.majhrs16.suite.syncvelocityproxy;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.Module;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;

/** SPI provider of the Velocity proxy federation role package. */
public final class SyncVelocityProxyModule implements Module {

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-velocity-proxy")
            .version(SemVer.of(1, 0, 0))
            .contractVersion(SemVer.of(1, 0, 0))
            .jvmRange(17, 0)
            .provide(Capability.of("velocity-proxy", SemVer.of(1, 0, 0)))
            .build();
    }
}
