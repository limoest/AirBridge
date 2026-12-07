package dev.limoest.airbridge;

/**
 * Plain class with no Xposed API references so MainActivity can query
 * LSPosed activation safely even when the module is disabled.
 */
public final class LspStatus {
    public static boolean isLspActive() {
        return false;
    }
}
