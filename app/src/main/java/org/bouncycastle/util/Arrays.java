package org.bouncycastle.util;

/**
 * Minimal compatibility shim for SMBJ's {@code NtlmV2Functions}, which calls
 * {@code org.bouncycastle.util.Arrays.copyOfRange(byte[], int, int)} directly.
 * Keeps BouncyCastle excluded from the APK without patching SMBJ bytecode.
 */
public final class Arrays {
    private Arrays() {}

    public static byte[] copyOfRange(byte[] original, int from, int to) {
        int newLength = to - from;
        if (newLength < 0) {
            throw new IllegalArgumentException(from + " > " + to);
        }
        byte[] copy = new byte[newLength];
        if (from < original.length) {
            System.arraycopy(original, from, copy, 0, Math.min(original.length - from, newLength));
        }
        return copy;
    }
}
