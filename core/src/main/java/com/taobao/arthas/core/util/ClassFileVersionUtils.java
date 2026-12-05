package com.taobao.arthas.core.util;

import com.alibaba.deps.org.objectweb.asm.Opcodes;

/**
 * Utility to check the version of a class file against the capability of the ASM
 * library bundled in Arthas.
 *
 * <p>Arthas enhances classes with the relocated ASM from {@code com.alibaba:repackage-asm}.
 * A class file that ASM can not parse makes {@code ClassReader} throw an
 * {@link IllegalArgumentException} such as
 * {@code Unsupported class file major version 72}, which aborts the enhancement of
 * the whole batch and produces an obscure error message for the user.</p>
 *
 * <p>Two cases must be detected explicitly:</p>
 * <ul>
 *   <li>a class file newer than the bundled ASM supports (e.g. JDK 28 class files when
 *       the bundled ASM only knows JDK 26);</li>
 *   <li>a class file compiled with {@code --enable-preview}: such files use the minor
 *       version {@code 0xFFFF}, which even a recent ASM refuses until preview support
 *       is implemented (see ASM release notes, e.g. "new Opcodes.V28 constant for
 *       Java 28 (no support of preview features yet)").</li>
 * </ul>
 *
 * @author arthas
 */
public final class ClassFileVersionUtils {

    /**
     * The highest class file major version supported by the bundled ASM.
     * Keep this in sync with {@code com.alibaba:repackage-asm}: {@code Opcodes.V28}
     * only exists when the bundled ASM is 9.11 or newer.
     */
    public static final int MAX_SUPPORTED_MAJOR_VERSION = Opcodes.V28;

    /** Class files compiled with {@code --enable-preview} use minor version 0xFFFF. */
    public static final int PREVIEW_MINOR_VERSION = 0xFFFF;

    private static final int CLASS_FILE_HEADER_LENGTH = 8;

    private ClassFileVersionUtils() {
    }

    /**
     * @return the class file major version (e.g. 72 for Java 28)
     */
    public static int getMajorVersion(byte[] classFileBuffer) {
        if (classFileBuffer == null || classFileBuffer.length < CLASS_FILE_HEADER_LENGTH) {
            return -1;
        }
        return ((classFileBuffer[6] & 0xFF) << 8) | (classFileBuffer[7] & 0xFF);
    }

    /**
     * @return the class file minor version (0xFFFF for preview class files)
     */
    public static int getMinorVersion(byte[] classFileBuffer) {
        if (classFileBuffer == null || classFileBuffer.length < CLASS_FILE_HEADER_LENGTH) {
            return -1;
        }
        return ((classFileBuffer[4] & 0xFF) << 8) | (classFileBuffer[5] & 0xFF);
    }

    public static boolean isPreview(byte[] classFileBuffer) {
        return getMinorVersion(classFileBuffer) == PREVIEW_MINOR_VERSION;
    }

    /**
     * Check whether the class file can be parsed by the bundled ASM.
     *
     * @return {@code null} when the class file is supported, otherwise a human readable
     *         reason which can be shown to the user directly.
     */
    public static String unsupportedReason(byte[] classFileBuffer) {
        if (classFileBuffer == null || classFileBuffer.length < CLASS_FILE_HEADER_LENGTH) {
            return null;
        }
        int major = getMajorVersion(classFileBuffer);
        int minor = getMinorVersion(classFileBuffer);
        if (minor == PREVIEW_MINOR_VERSION) {
            return "preview class file (version " + major + "." + minor + ") is not supported by the bundled ASM, "
                    + "this class is skipped. Compile without --enable-preview, or upgrade the bundled ASM/repackage-asm";
        }
        if (major > MAX_SUPPORTED_MAJOR_VERSION) {
            return "class file major version " + major + " is not supported by the bundled ASM (max "
                    + MAX_SUPPORTED_MAJOR_VERSION + "), this class is skipped. Upgrade the bundled ASM/repackage-asm";
        }
        return null;
    }
}
