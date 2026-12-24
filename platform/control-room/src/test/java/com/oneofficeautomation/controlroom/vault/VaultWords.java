package com.oneofficeautomation.controlroom.vault;

/** Lets tests of other packages read the vault's own words. */
public final class VaultWords {
    private VaultWords() {}
    public static String why(java.io.IOException e) { return ExternalVaults.why(e); }
}
