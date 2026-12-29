package cc.ginpika.rukksh.config;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class InstanceEnvironmentTest {

    @Test
    void parsesCommonLinuxOsReleaseFiles() {
        var debian = InstanceEnvironment.parseOsRelease("""
                PRETTY_NAME="Debian GNU/Linux 12 (bookworm)"
                NAME="Debian GNU/Linux"
                VERSION_ID="12"
                ID=debian
                """);
        assertEquals(new InstanceEnvironment.OsSpec("Debian", "12"), debian);
        assertEquals("Service · Debian 12",
                InstanceEnvironment.format("service", debian.os(), debian.version()).label());

        var ubuntu = InstanceEnvironment.parseOsRelease("""
                NAME="Ubuntu"
                VERSION_ID="24.04"
                ID=ubuntu
                """);
        assertEquals("Service · Ubuntu 24.04",
                InstanceEnvironment.format("service", ubuntu.os(), ubuntu.version()).label());

        var prettyOnly = InstanceEnvironment.parseOsRelease("""
                PRETTY_NAME="NixOS 24.11 (Vicuna)"
                """);
        assertEquals("NixOS 24.11", prettyOnly.os());
        assertEquals("", prettyOnly.version());
    }

    @Test
    void formatsDesktopAndServiceLabels() {
        var mac = InstanceEnvironment.format("desktop", "macOS", "26.7.5");
        assertEquals("desktop", mac.mode());
        assertEquals("Desktop · macOS 26.7.5", mac.label());

        var win = InstanceEnvironment.parseJavaOs("Windows 11", "10.0");
        assertEquals("Desktop · Windows 11",
                InstanceEnvironment.format("desktop", win.os(), win.version()).label());
    }
}
