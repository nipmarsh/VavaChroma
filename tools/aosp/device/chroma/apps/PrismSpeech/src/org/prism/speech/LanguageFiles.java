package org.prism.speech;

import java.io.File;
import java.util.Arrays;

/**
 * The language files, files/LANG/, LANG = fr, en, ...: {encoder,decoder,joiner}.onnx and tokens.txt of a streaming
 * model, or those of a Moonshine model, which takes whole phrases (ja). jni/speech.c tells them apart the same way. No
 * Android classes.
 */
final class LanguageFiles {
    private static final String[] STREAMING = {"encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"};
    private static final String[] PHRASES = {"encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"};

    /** Our name for a file of an archive (the 8-bit models say so in theirs); null = not needed. */
    static String file(String name) {
        String n = name.replace(".int8.onnx", ".onnx");
        return Arrays.asList(STREAMING).contains(n) || Arrays.asList(PHRASES).contains(n) ? n : null;
    }

    static boolean complete(File dir) {
        return all(dir, STREAMING) || all(dir, PHRASES);
    }

    private static boolean all(File dir, String[] files) {
        for (String f : files) if (new File(dir, f).length() == 0) return false;
        return true;
    }

    private LanguageFiles() {}
}
