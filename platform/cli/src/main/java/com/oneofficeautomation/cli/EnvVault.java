package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.SecureString;
import com.oneofficeautomation.sdk.VaultNames;

import java.util.Locale;

/**
 * Development vault: reference locker/credential/attribute reads the environment variable
 * OOA_SECRET_LOCKER_CREDENTIAL_ATTRIBUTE. Production uses One CommandCenter vault (OpenBao or external).
 */
final class EnvVault implements CredentialVault {
    /**
     * The variable a reference is read from: OOA_SECRET_ and the reference in capitals with / - and . as _ (RU-018:
     * every character the name rule allows becomes one a shell can set).
     */
    static String key(String ref) {
        return "OOA_SECRET_" + ref.strip().replace('/', '_').replace('-', '_').replace('.', '_').toUpperCase(Locale.ROOT);
    }

    @Override public SecureString getSecret(String ref, String principal) {
        VaultNames.check(ref, 3, 3);
        String key = key(ref);
        String v = System.getenv(key);
        // the older key kept the dots, for references set up before 17 Dec 2026
        if (v == null) v = System.getenv("OOA_SECRET_" + ref.strip().replace('/', '_').replace('-', '_').toUpperCase(Locale.ROOT));
        if (v == null) throw new OoaException("VAULT.NOT_FOUND", "Credential '" + ref + "' not found",
                "For local testing set the environment variable " + key + " before starting OneAgentStudio.");
        return new SecureString(v, ref);
    }
}
