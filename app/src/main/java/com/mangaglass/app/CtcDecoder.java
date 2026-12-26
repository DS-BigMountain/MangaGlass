package com.mangaglass.app;

import java.nio.FloatBuffer;

final class CtcDecoder {
    static final class Result {
        final String text;
        final float confidence;
        Result(String text, float confidence) { this.text = text; this.confidence = confidence; }
    }

    private CtcDecoder() {}

    static String[] alphabet(String dictionary) {
        String normalized = dictionary == null ? "" : dictionary.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        int count = lines.length;
        if (count > 0 && lines[count - 1].isEmpty()) count--;
        String[] alphabet = new String[count + 2];
        alphabet[0] = "";
        System.arraycopy(lines, 0, alphabet, 1, count);
        alphabet[alphabet.length - 1] = " ";
        return alphabet;
    }

    static Result decode(float[] logits, int steps, int classes, String[] alphabet) {
        return decode(logits, 0, steps, classes, alphabet);
    }

    static Result decode(float[] logits, int baseOffset, int steps, int classes, String[] alphabet) {
        if (steps < 1 || classes != alphabet.length) throw new IllegalArgumentException("识别字典与模型不匹配");
        StringBuilder text = new StringBuilder();
        int previous = -1;
        double confidence = 0;
        int count = 0;
        for (int t = 0; t < steps; t++) {
            int offset = baseOffset + t * classes;
            int best = 0;
            float bestScore = logits[offset];
            for (int c = 1; c < classes; c++) {
                float score = logits[offset + c];
                if (score > bestScore) { bestScore = score; best = c; }
            }
            if (best != 0 && best != previous) {
                text.append(alphabet[best]);
                confidence += bestScore;
                count++;
            }
            previous = best;
        }
        return new Result(text.toString(), count == 0 ? 0f : (float) (confidence / count));
    }

    static boolean isProbabilityDistribution(float[] row, int classes) {
        if (classes < 2 || row.length < classes) return false;
        double sum = 0.0;
        for (int c = 0; c < classes; c++) {
            float v = row[c];
            if (Float.isNaN(v) || v < -1e-4f || v > 1.0001f) return false;
            sum += v;
        }
        return Math.abs(sum - 1.0) < 1e-2;
    }

    static Result decodeFromBuffer(FloatBuffer buffer, int baseOffset, int steps, int classes,
                                   String[] alphabet, float[] rowBuf, boolean probabilityOutput) {
        if (steps < 1 || classes != alphabet.length) throw new IllegalArgumentException("识别字典与模型不匹配");
        StringBuilder text = new StringBuilder();
        int previous = -1;
        double confidence = 0;
        int count = 0;
        for (int t = 0; t < steps; t++) {
            int rowPos = baseOffset + t * classes;
            if (probabilityOutput && buffer.get(rowPos) > 0.501f) {
                previous = 0;
                continue;
            }
            buffer.position(rowPos);
            buffer.get(rowBuf, 0, classes);
            int best = 0;
            float bestScore = rowBuf[0];
            for (int c = 1; c < classes; c++) {
                float score = rowBuf[c];
                if (score > bestScore) { bestScore = score; best = c; }
            }
            if (best != 0 && best != previous) {
                text.append(alphabet[best]);
                confidence += bestScore;
                count++;
            }
            previous = best;
        }
        return new Result(text.toString(), count == 0 ? 0f : (float) (confidence / count));
    }
}
