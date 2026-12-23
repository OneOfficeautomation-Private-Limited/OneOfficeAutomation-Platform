package com.oneofficeautomation.packages;

/** Plain-language reasons for network failures: the toolkits' name for {@link com.oneofficeautomation.sdk.NetErrors}. */
public final class NetErrors {
    private NetErrors() {}

    public static String reason(Throwable e, String target) { return com.oneofficeautomation.sdk.NetErrors.reason(e, target); }

    public static String clean(String m) { return com.oneofficeautomation.sdk.NetErrors.clean(m); }
}
