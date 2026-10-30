package dev.omniflow.z1;

import dev.omniflow.omniflow.ZipProbeEntrypoint;

/**
 * Intentionally trivial executable test for Core's parent-first interface.
 * No Android Context, network calls, permissions or feature integration.
 */
public final class ProbeEntry implements ZipProbeEntrypoint {
    public ProbeEntry() {}
    @Override public String selfTest() { return "OMNIFLOW_Z1_OK"; }
}
