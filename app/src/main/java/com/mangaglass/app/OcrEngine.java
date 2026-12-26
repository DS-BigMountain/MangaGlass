package com.mangaglass.app;

import ai.onnxruntime.OrtException;
import android.content.Context;
import android.graphics.Bitmap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

final class OcrEngine {
    interface Progress { void update(String message); }
    static final String AUTO = "auto", JAPANESE = "ja", ENGLISH = "en", KOREAN = "ko";
    private static final int MAX_REC_BATCH = 16;
    private static final int BATCH_WIDTH_BUDGET = 5120;
    private static final int MAX_BATCHED_WIDTH = 2048;
    private static final int MAX_CLS_BATCH = 16;
    private static final int MAX_PRE_REC_BOXES = 384;
    private static final int MAX_REGIONS = 256;
    private static OcrRuntime shared;

    private OcrEngine() {}

    static synchronized OcrRuntime runtime(Context context, Progress progress) throws Exception {
        if (shared == null) shared = new OcrRuntime(context, progress == null ? null : progress::update);
        return shared;
    }

    static synchronized void release() {
        if (shared != null) { shared.release(); shared = null; }
    }

    static boolean available(Context context) { return OcrModels.available(context); }

    static void prewarm(Context context, String language) {
        if (context == null) return;
        try {
            runtime(context.getApplicationContext(), null).warmUp(language);
        } catch (Exception ignored) { }
    }

    static boolean shouldUseMangaEngine(List<int[]> boxes, String language, boolean mangaAvailable) {
        if (boxes == null || boxes.isEmpty() || !mangaAvailable) return false;
        if (!AUTO.equals(language) && !JAPANESE.equals(language)) return false;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        int vertical = 0;
        int tallColumns = 0;
        long vertArea = 0;
        long totalArea = 0;
        for (int[] box : boxes) {
            int w = box[2] - box[0], h = box[3] - box[1];
            if (box[0] < minX) minX = box[0];
            if (box[1] < minY) minY = box[1];
            if (box[2] > maxX) maxX = box[2];
            if (box[3] > maxY) maxY = box[3];
            long area = Math.max(0L, (long) w * h);
            totalArea += area;
            if (w > 0 && h >= 24 && h * 5 > w * 6) {
                vertical++;
                vertArea += area;
                if (h >= 48 && h * 2 >= w * 3) tallColumns++;
            }
        }
        int spanW = maxX - minX, spanH = maxY - minY;
        if (boxes.size() >= 2 && spanH < 64 && spanW > spanH * 4) return false;
        double share = vertical / (double) boxes.size();
        double areaShare = totalArea > 0 ? vertArea / (double) totalArea : 0.0;
        if (JAPANESE.equals(language)) {
            return share >= .30 || (tallColumns >= 5 && areaShare >= .40);
        }
        if (vertical >= 2 && share >= .40) return true;
        if (tallColumns >= 8 && areaShare >= .45 && share >= .18) return true;
        if (boxes.size() == 1 && vertical == 1) {
            int[] only = boxes.get(0);
            return (only[3] - only[1]) > (only[2] - only[0]) * 2;
        }
        return false;
    }

    static boolean isStrongVerticalManga(List<int[]> boxes, int imageWidth) {
        if (boxes == null || boxes.size() < 3) return false;
        int vertical = 0;
        int tallColumns = 0;
        long vertArea = 0;
        long totalArea = 0;
        for (int[] box : boxes) {
            int w = box[2] - box[0], h = box[3] - box[1];
            long area = Math.max(0L, (long) w * h);
            totalArea += area;
            if (w > 0 && h >= 24 && h * 5 > w * 6) {
                vertical++;
                vertArea += area;
                if (h >= 48 && h * 2 >= w * 3) tallColumns++;
            }
            if (h > 0 && w > h * 4 && w > imageWidth * .25f) return false;
        }
        if (vertical >= 3 && vertical * 10 >= boxes.size() * 7) return true;
        return tallColumns >= 6 && totalArea > 0 && vertArea * 10L >= totalArea * 6L
                && vertical * 10 >= boxes.size() * 4;
    }

    static boolean shouldFallbackFromManga(List<OcrLine> lines, String language) {
        if (lines == null || lines.isEmpty()) return true;
        double sum = 0;
        int count = 0;
        for (OcrLine line : lines) {
            if (line.text != null && !line.text.trim().isEmpty()) {
                sum += line.confidence;
                count++;
            }
        }
        if (count == 0) return true;
        return AUTO.equals(language) && (sum / count) < .75;
    }

    private static boolean shouldFallbackFromFastManga(List<OcrLine> lines) {
        if (lines == null || lines.size() < 2) return true;
        double sum = 0;
        int count = 0;
        boolean hasCjk = false;
        for (OcrLine line : lines) {
            if (line.text != null && !line.text.trim().isEmpty()) {
                sum += line.confidence;
                count++;
                if (!hasCjk && hasKanaOrHan(line.text)) hasCjk = true;
            }
        }
        return count < 2 || !hasCjk || (sum / count) < .78;
    }

    static List<OcrRegion> detectGeometry(Context context, Bitmap bitmap) throws Exception {
        if (context == null || bitmap == null || !available(context)) return Collections.emptyList();
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        if (width < 8 || height < 8) return Collections.emptyList();
        OcrRuntime runtime = runtime(context, null);
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        OcrGrouping.Pixels source = (x, y) -> pixels[y * width + x];
        List<int[]> boxes = detect(runtime, pixels, width, height, source);
        if (boxes.isEmpty()) return Collections.emptyList();
        OcrGrouping.Scratch scratch = new OcrGrouping.Scratch();
        List<OcrLine> lines = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) {
            if ((i & 7) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int[] ink = tightenPadded(boxes.get(i), source, width, height, scratch);
            lines.add(new OcrLine(ink, " ", 1f));
        }
        return OcrGrouping.group(lines, source, width, height, scratch);
    }

    static List<OcrRegion> recognize(Context context, Bitmap bitmap, String language, Progress progress) throws Exception {
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        if (width < 8 || height < 8) throw new IllegalArgumentException("画面尺寸无效，请重新截取");
        OcrRuntime runtime = runtime(context, progress);
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        OcrGrouping.Pixels source = (x, y) -> pixels[y * width + x];
        Progress report = progress == null ? message -> { } : progress;

        report.update("识别中");
        List<OcrLine> lines = null;
        List<int[]> cachedMangaBoxes = null;
        if (JAPANESE.equals(language) && runtime.mangaAvailable()) {
            cachedMangaBoxes = detectManga(runtime, pixels, width, height, source);
            if (isStrongVerticalManga(cachedMangaBoxes, width)) {
                List<OcrLine> fastLines = recognizeMangaFromBoxes(runtime, pixels, width, height, cachedMangaBoxes);
                if (!shouldFallbackFromFastManga(fastLines)) {
                    lines = fastLines;
                }
            }
        }
        if (lines == null) {
            List<int[]> boxes = capBoxesPreRecognition(detect(runtime, pixels, width, height, source));
            boolean manga = shouldUseMangaEngine(boxes, language, runtime.mangaAvailable());
            if (manga) {
                List<int[]> mangaBoxes = cachedMangaBoxes != null
                        ? cachedMangaBoxes : detectManga(runtime, pixels, width, height, source);
                lines = recognizeMangaFromBoxes(runtime, pixels, width, height, mangaBoxes);
                if (shouldFallbackFromManga(lines, language)) {
                    lines = recognizeGeneral(runtime, pixels, width, height, boxes, language, report);
                }
            } else {
                lines = recognizeGeneral(runtime, pixels, width, height, boxes, language, report);
            }
        }
        if (lines.isEmpty()) return Collections.emptyList();

        OcrGrouping.Scratch scratch = new OcrGrouping.Scratch();
        for (int i = 0; i < lines.size(); i++) {
            if ((i & 7) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedException();
            OcrLine line = lines.get(i);
            int[] ink = tightenPadded(line.rect, source, width, height, scratch);
            line.rect[0] = ink[0]; line.rect[1] = ink[1]; line.rect[2] = ink[2]; line.rect[3] = ink[3];
        }
        List<OcrRegion> regions = OcrGrouping.group(lines, source, width, height, scratch);
        if (regions.size() > MAX_REGIONS) {
            regions = capRegions(regions, MAX_REGIONS);
        }
        return regions;
    }

    static List<int[]> capBoxesPreRecognition(List<int[]> boxes) {
        if (boxes == null || boxes.size() <= MAX_PRE_REC_BOXES) return boxes;
        List<int[]> ranked = new ArrayList<>(boxes);
        ranked.sort((a, b) -> Long.compare(
                (long) (b[2] - b[0]) * (b[3] - b[1]),
                (long) (a[2] - a[0]) * (a[3] - a[1])));
        List<int[]> kept = new ArrayList<>(ranked.subList(0, MAX_PRE_REC_BOXES));
        kept.sort(Comparator.comparingInt((int[] box) -> box[1]).thenComparingInt(box -> box[0]));
        return kept;
    }

    static List<OcrRegion> capRegions(List<OcrRegion> regions, int limit) {
        if (regions == null || regions.size() <= limit) return regions;
        List<OcrRegion> translatable = new ArrayList<>(regions.size());
        for (OcrRegion r : regions) {
            if (needsTranslationQuick(r.text)) translatable.add(r);
        }
        List<OcrRegion> pool = translatable.size() >= Math.min(limit, 32) ? translatable : regions;
        if (pool.size() <= limit) {
            for (int i = 0; i < pool.size(); i++) pool.get(i).id = i + 1;
            return pool;
        }
        List<Integer> order = new ArrayList<>(pool.size());
        for (int i = 0; i < pool.size(); i++) order.add(i);
        order.sort((a, b) -> Double.compare(regionSalience(pool.get(b)), regionSalience(pool.get(a))));
        boolean[] keep = new boolean[pool.size()];
        for (int k = 0; k < limit; k++) keep[order.get(k)] = true;
        List<OcrRegion> out = new ArrayList<>(limit);
        for (int i = 0; i < pool.size(); i++) {
            if (keep[i]) {
                OcrRegion r = pool.get(i);
                r.id = out.size() + 1;
                out.add(r);
            }
        }
        return out;
    }

    private static double regionSalience(OcrRegion r) {
        int len = r.text == null ? 0 : r.text.trim().length();
        double area = (double) r.width() * r.height();
        return r.lines.size() * 120.0 + Math.min(len, 80) * 18.0 + area / 128.0 + r.lineHeight * 6.0;
    }

    private static boolean needsTranslationQuick(String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return false;
        int latinRun = 0, maxLatinRun = 0;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp >= 0x3040 && cp <= 0x30FF) || (cp >= 0xFF65 && cp <= 0xFF9F)
                    || (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF)
                    || (cp >= 0xAC00 && cp <= 0xD7AF) || (cp >= 0x0400 && cp <= 0x052F)
                    || (cp >= 0x0600 && cp <= 0x06FF) || (cp >= 0x0590 && cp <= 0x05FF)
                    || (cp >= 0x0E00 && cp <= 0x0E7F) || (cp >= 0x0370 && cp <= 0x03FF)
                    || (cp >= 0x0900 && cp <= 0x097F)) {
                return true;
            }
            if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')
                    || (cp >= 0x00C0 && cp <= 0x024F) || (cp >= 0x1E00 && cp <= 0x1EFF)) {
                latinRun++;
                if (latinRun > maxLatinRun) maxLatinRun = latinRun;
            } else {
                latinRun = 0;
            }
        }
        return maxLatinRun >= 2;
    }

    private static int[] tightenPadded(int[] rect, OcrGrouping.Pixels source, int width, int height,
                                       OcrGrouping.Scratch scratch) {
        int[] ink = OcrGrouping.tighten(rect, source, width, height, scratch);
        if (OcrRegion.valid(ink)) {
            ink[0] = Math.max(0, ink[0] - 1);
            ink[1] = Math.max(0, ink[1] - 1);
            ink[2] = Math.min(width, ink[2] + 1);
            ink[3] = Math.min(height, ink[3] + 1);
        }
        return ink;
    }

    private static List<int[]> detect(OcrRuntime runtime, int[] pixels, int width, int height,
                                      OcrGrouping.Pixels source) throws Exception {
        OcrRuntime.Graph detector = runtime.detector();
        float scale = Math.min(1f, 1600f / Math.max(width, height));
        int outWidth = Math.max(32, Math.round(width * scale / 32f) * 32);
        int outHeight = Math.max(32, Math.round(height * scale / 32f) * 32);
        float[] input = OcrTensor.detection(pixels, width, height, outWidth, outHeight);
        long[][] shape = new long[1][];
        float[] map = runtime.run(detector.session, detector.inputName, input,
                new long[]{1, 3, outHeight, outWidth}, shape);
        int mapHeight = (int) shape[0][2], mapWidth = (int) shape[0][3];
        return DbPostProcessor.boxes(map, mapWidth, mapHeight, width, height,
                DbPostProcessor.Params.GENERAL, source);
    }

    private static List<int[]> detectManga(OcrRuntime runtime, int[] pixels, int width, int height,
                                           OcrGrouping.Pixels source) throws Exception {
        int longSide = Math.max(width, height), shortSide = Math.max(1, Math.min(width, height));
        double ratio = 960.0 / longSide;
        if (longSide / (double) shortSide > 2.0)
            ratio = Math.min(1.0, Math.sqrt(0.75 * 960.0 * 960.0 / ((double) width * height)));
        int outWidth = Math.max(32, (int) Math.round(width * ratio / 32) * 32);
        int outHeight = Math.max(32, (int) Math.round(height * ratio / 32) * 32);
        OcrRuntime.Graph detector = runtime.mangaDetector();
        float[] input = OcrTensor.detection(pixels, width, height, outWidth, outHeight);
        long[][] shape = new long[1][];
        float[] map = runtime.run(detector.session, detector.inputName, input,
                new long[]{1, 3, outHeight, outWidth}, shape);
        return DbPostProcessor.boxes(map, (int) shape[0][3], (int) shape[0][2], width, height,
                DbPostProcessor.Params.MANGA, source);
    }

    private static List<OcrLine> recognizeGeneral(OcrRuntime runtime, int[] pixels, int width, int height,
                                                  List<int[]> boxes, String language, Progress progress) throws Exception {
        if (boxes.isEmpty()) return Collections.emptyList();
        boolean[] upright = new boolean[boxes.size()];
        List<Integer> allIndices = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) allIndices.add(i);

        if (!AUTO.equals(language)) {
            progress.update("识别中");
            OcrRuntime.Graph model = runtime.recognizer(language);
            if (model == null || model.alphabet == null) return Collections.emptyList();
            OcrLine[] out = new OcrLine[boxes.size()];
            recognizeSubset(runtime, model, language, pixels, width, height, boxes, upright, allIndices, out);
            List<OcrLine> lines = new ArrayList<>(Arrays.asList(out));
            maybeRetryUpsideDown(runtime, model, language, pixels, width, height, boxes, lines);
            return filterGeneralLines(lines);
        }

        progress.update("识别中");
        OcrRuntime.Graph primary = runtime.recognizer(JAPANESE);
        if (primary == null || primary.alphabet == null) return Collections.emptyList();
        OcrLine[] lineArr = new OcrLine[boxes.size()];
        recognizeSubset(runtime, primary, JAPANESE, pixels, width, height, boxes, upright, allIndices, lineArr);
        List<OcrLine> lines = new ArrayList<>(Arrays.asList(lineArr));

        long startedAt = System.nanoTime();
        long budgetNanos = 5_000_000_000L;
        if (!isSatisfied(lines)) {
            int kanaLines = countKanaLines(lines);
            for (String candidateLanguage : Arrays.asList(ENGLISH, KOREAN)) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (System.nanoTime() - startedAt >= budgetNanos) break;
                List<Integer> uncertain = new ArrayList<>();
                boolean anyLatin = false;
                int lowConfSubstantialNonKana = 0;
                for (int i = 0; i < lines.size(); i++) {
                    OcrLine line = lines.get(i);
                    if (line == null) continue;
                    if (line.confidence >= .92f) continue;
                    if (quality(line) < .90f) {
                        uncertain.add(i);
                        if (!anyLatin && hasLatinLetters(line.text)) anyLatin = true;
                        if (line.confidence < .78f && line.width() >= 20 && line.height() >= 10
                                && !hasKana(line.text)) {
                            lowConfSubstantialNonKana++;
                        }
                    }
                }
                if (uncertain.isEmpty()) break;
                double avgQ = averageQuality(lines);
                if (ENGLISH.equals(candidateLanguage) && !anyLatin && avgQ >= .70) continue;
                if (KOREAN.equals(candidateLanguage)) {
                    if (kanaLines >= 2 && avgQ >= .72) continue;
                    if (lowConfSubstantialNonKana < 2) continue;
                }

                OcrRuntime.Graph model = runtime.recognizer(candidateLanguage);
                if (model == null || model.alphabet == null) continue;
                boolean isKorean = KOREAN.equals(candidateLanguage);
                if (uncertain.size() <= 4) {
                    OcrLine[] candArr = new OcrLine[boxes.size()];
                    recognizeSubset(runtime, model, candidateLanguage, pixels, width, height, boxes, upright, uncertain, candArr);
                    for (int idx : uncertain) {
                        OcrLine cand = candArr[idx];
                        if (cand == null) continue;
                        OcrLine prev = lines.get(idx);
                        float oldQ = quality(prev);
                        float newQ = quality(cand);
                        if (isKorean && oldQ >= .65f && !hasHangul(cand.text) && newQ <= oldQ + .08f) continue;
                        if (newQ > oldQ) lines.set(idx, cand);
                    }
                } else {
                    List<Integer> ranked = new ArrayList<>(uncertain);
                    ranked.sort((a, b) -> {
                        float qa = quality(lines.get(a)), qb = quality(lines.get(b));
                        boolean lowA = qa < .80f, lowB = qb < .80f;
                        if (lowA != lowB) return lowA ? -1 : 1;
                        long areaA = (long) lines.get(a).width() * lines.get(a).height();
                        long areaB = (long) lines.get(b).width() * lines.get(b).height();
                        return Long.compare(areaB, areaA);
                    });
                    List<Integer> probes = new ArrayList<>(3);
                    for (int idx : ranked) {
                        if (lines.get(idx).width() >= 20 && lines.get(idx).height() >= 8) probes.add(idx);
                        if (probes.size() == 3) break;
                    }
                    if (probes.isEmpty()) {
                        for (int k = 0; k < Math.min(3, ranked.size()); k++) probes.add(ranked.get(k));
                    }
                    OcrLine[] probeOut = new OcrLine[boxes.size()];
                    recognizeSubset(runtime, model, candidateLanguage, pixels, width, height, boxes, upright, probes, probeOut);
                    boolean promoted = false;
                    for (int idx : probes) {
                        OcrLine cand = probeOut[idx];
                        if (cand == null) continue;
                        float oldQ = quality(lines.get(idx));
                        float newQ = quality(cand);
                        if (isKorean) {
                            if (hasHangul(cand.text) && newQ >= .72f
                                    && (newQ > oldQ + .05f || oldQ < .60f)) {
                                promoted = true;
                            }
                            if (newQ > oldQ && (hasHangul(cand.text) || oldQ < .65f)) {
                                lines.set(idx, cand);
                            }
                        } else {
                            if ((newQ >= .75f && newQ > oldQ + .05f) || (oldQ < .60f && newQ >= .68f)) promoted = true;
                            if (newQ > oldQ) lines.set(idx, cand);
                        }
                    }
                    if (promoted) {
                        List<Integer> rest = new ArrayList<>(uncertain.size());
                        for (int idx : uncertain) if (!probes.contains(idx)) rest.add(idx);
                        if (!rest.isEmpty()) {
                            OcrLine[] restOut = new OcrLine[boxes.size()];
                            recognizeSubset(runtime, model, candidateLanguage, pixels, width, height, boxes, upright, rest, restOut);
                            for (int idx : rest) {
                                if (restOut[idx] != null && quality(restOut[idx]) > quality(lines.get(idx))) {
                                    lines.set(idx, restOut[idx]);
                                }
                            }
                        }
                    }
                }
                if (isSatisfied(lines)) break;
            }
        }
        maybeRetryUpsideDown(runtime, primary, JAPANESE, pixels, width, height, boxes, lines);
        return filterGeneralLines(lines);
    }

    private static void maybeRetryUpsideDown(OcrRuntime runtime, OcrRuntime.Graph model, String modelLanguage,
                                             int[] pixels, int width, int height, List<int[]> boxes,
                                             List<OcrLine> lines) throws Exception {
        int horizTotal = 0, horizGood = 0;
        double confSum = 0;
        List<Integer> weakHoriz = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            int[] b = boxes.get(i);
            int bw = b[2] - b[0], bh = b[3] - b[1];
            if (bh > bw * 3 / 2) continue;
            horizTotal++;
            OcrLine line = lines.get(i);
            float c = line == null ? 0f : line.confidence;
            confSum += c;
            if (c >= .65f && line.text != null && !line.text.trim().isEmpty()) horizGood++;
            else if (bw >= 16 && bh >= 10) weakHoriz.add(i);
        }
        if (horizTotal < 2 || weakHoriz.isEmpty()) return;
        if (horizGood * 10 >= horizTotal * 5 && (confSum / horizTotal) >= .55) return;

        boolean[] upsideDown = classifyOrientation(runtime, pixels, width, height, boxes);
        List<Integer> toRetry = new ArrayList<>();
        for (int idx : weakHoriz) {
            if (upsideDown[idx]) toRetry.add(idx);
        }
        if (toRetry.isEmpty()) return;
        OcrLine[] flipped = new OcrLine[boxes.size()];
        recognizeSubset(runtime, model, modelLanguage, pixels, width, height, boxes, upsideDown, toRetry, flipped);
        for (int idx : toRetry) {
            OcrLine cand = flipped[idx];
            if (cand == null || cand.text == null || cand.text.trim().isEmpty()) continue;
            OcrLine prev = lines.get(idx);
            float prevConf = prev == null ? 0f : prev.confidence;
            if (cand.confidence >= .65f && cand.confidence > prevConf + .08f) {
                lines.set(idx, cand);
            }
        }
    }

    private static void recognizeSubset(OcrRuntime runtime, OcrRuntime.Graph model, String modelLanguage,
                                        int[] pixels, int width, int height, List<int[]> boxes,
                                        boolean[] upsideDown, List<Integer> indices, OcrLine[] out) throws Exception {
        int inputHeight = model.height(48);
        int fixedWidth = model.width();
        boolean canBatch = model.supportsBatch() && indices.size() >= 2;
        List<int[]> horizItems = new ArrayList<>(indices.size());
        List<Integer> tallItems = new ArrayList<>();

        for (int idx : indices) {
            int[] box = boxes.get(idx);
            int bw = box[2] - box[0], bh = box[3] - box[1];
            boolean tall = bh > bw * 3 / 2;
            if (tall || !canBatch) {
                tallItems.add(idx);
            } else {
                int cw = fixedWidth > 0 ? fixedWidth
                        : Math.max(8, (int) Math.ceil((float) inputHeight * bw / Math.max(1, bh)));
                if (cw > 4096) {
                    out[idx] = new OcrLine(box, " ", 0);
                } else {
                    int tw = fixedWidth > 0 ? fixedWidth : Math.max(320, ((cw + 15) / 16) * 16);
                    horizItems.add(new int[]{idx, cw, tw});
                }
            }
        }

        if (!horizItems.isEmpty()) {
            horizItems.sort((a, b) -> Integer.compare(a[2], b[2]));
            float[] batchBuf = null;
            int pos = 0;
            while (pos < horizItems.size()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int startW = horizItems.get(pos)[2];
                int maxBatch = maxBatchForWidth(startW);
                int end = pos + 1;
                int maxW = startW;
                while (end < horizItems.size() && end - pos < maxBatch) {
                    int nextW = horizItems.get(end)[2];
                    if (nextW > MAX_BATCHED_WIDTH) break;
                    if (nextW > startW && nextW > Math.min(startW + 96, (int) (startW * 1.30f))) break;
                    if ((end - pos + 1) * nextW > BATCH_WIDTH_BUDGET) break;
                    maxW = nextW;
                    end++;
                }
                int batchSize = end - pos;
                if (batchSize == 1) {
                    int[] item = horizItems.get(pos);
                    out[item[0]] = recognizeLine(runtime, model, modelLanguage, pixels, width, height,
                            boxes.get(item[0]), upsideDown[item[0]]);
                } else {
                    int plane = 3 * inputHeight * maxW;
                    int needed = batchSize * plane;
                    if (batchBuf == null || batchBuf.length < needed) batchBuf = new float[needed];
                    else Arrays.fill(batchBuf, 0, needed, 0f);
                    for (int b = 0; b < batchSize; b++) {
                        int[] item = horizItems.get(pos + b);
                        OcrTensor.recognitionInto(batchBuf, b * plane, pixels, width, height,
                                boxes.get(item[0]), maxW, inputHeight, item[1],
                                upsideDown[item[0]], false, false, 1, false);
                    }
                    try {
                        CtcDecoder.Result[] decoded = runtime.runCtc(model, batchBuf, needed,
                                new long[]{batchSize, 3, inputHeight, maxW});
                        for (int b = 0; b < batchSize; b++) {
                            int idx = horizItems.get(pos + b)[0];
                            out[idx] = new OcrLine(boxes.get(idx), decoded[b].text, decoded[b].confidence);
                        }
                    } catch (OrtException batchUnsupported) {
                        for (int b = 0; b < batchSize; b++) {
                            int idx = horizItems.get(pos + b)[0];
                            out[idx] = recognizeLine(runtime, model, modelLanguage, pixels, width, height,
                                    boxes.get(idx), upsideDown[idx]);
                        }
                    }
                }
                pos = end;
            }
        }

        if (!tallItems.isEmpty()) {
            recognizeTallSubset(runtime, model, modelLanguage, pixels, width, height, boxes, upsideDown, tallItems, out);
        }
    }

    private static void recognizeTallSubset(OcrRuntime runtime, OcrRuntime.Graph model, String modelLanguage,
                                            int[] pixels, int width, int height, List<int[]> boxes,
                                            boolean[] upsideDown, List<Integer> tallItems, OcrLine[] out) throws Exception {
        if (!model.supportsBatch() || tallItems.size() < 2) {
            for (int i = 0; i < tallItems.size(); i++) {
                if ((i & 3) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int idx = tallItems.get(i);
                out[idx] = recognizeLine(runtime, model, modelLanguage, pixels, width, height,
                        boxes.get(idx), upsideDown[idx]);
            }
            return;
        }
        int inputHeight = model.height(48);
        int fixedWidth = model.width();
        if (ENGLISH.equals(modelLanguage)) {
            OcrLine[] quarterOut = runTallBatch(runtime, model, pixels, width, height, boxes,
                    tallItems, inputHeight, fixedWidth, false, true);
            for (int i = 0; i < tallItems.size(); i++) {
                if ((i & 3) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int idx = tallItems.get(i);
                int[] box = boxes.get(idx);
                OcrLine best = quarterOut[i] != null ? quarterOut[i] : new OcrLine(box, "", 0);
                if (best.confidence < .85f && (box[2] - box[0]) >= 12) {
                    int ratio = Math.max(1, (int) Math.round((double) (box[3] - box[1]) / Math.max(1, box[2] - box[0])));
                    int alt = Math.max(1, (int) Math.round((box[3] - box[1]) / Math.max(1.0, (box[2] - box[0]) * 1.4)));
                    int[] candidates = {ratio, alt};
                    for (int k = 0; k < candidates.length; k++) {
                        if (k > 0 && candidates[k] == candidates[0]) continue;
                        OcrLine line = attempt(runtime, model, pixels, width, height, box, false, true, false, candidates[k]);
                        if (line.confidence > best.confidence) best = line;
                        if (best.confidence >= .88f) break;
                    }
                }
                out[idx] = best;
            }
            return;
        }

        OcrLine[] firstPass = runTallBatch(runtime, model, pixels, width, height, boxes,
                tallItems, inputHeight, fixedWidth, true, false);
        List<Integer> quarterRetry = new ArrayList<>();
        for (int i = 0; i < tallItems.size(); i++) {
            if ((i & 3) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int idx = tallItems.get(i);
            int[] box = boxes.get(idx);
            OcrLine best = firstPass[i] != null ? firstPass[i] : new OcrLine(box, "", 0);
            if (best.confidence < .88f && best.confidence >= .15f) {
                int ratio = Math.max(1, (int) Math.round((double) (box[3] - box[1]) / Math.max(1, box[2] - box[0])));
                int alt = Math.max(1, (int) Math.round((box[3] - box[1]) / Math.max(1.0, (box[2] - box[0]) * 1.4)));
                int[] extra = {ratio + 1, ratio + 2, alt};
                for (int k = 0; k < extra.length; k++) {
                    int blocks = extra[k];
                    if (blocks == ratio) continue;
                    if (k == 1 && ratio >= 3 && best.confidence < .30f) continue;
                    boolean dup = false;
                    for (int j = 0; j < k; j++) if (extra[j] == blocks) { dup = true; break; }
                    if (dup) continue;
                    OcrLine line = attempt(runtime, model, pixels, width, height, box, false, true, false, blocks);
                    if (line.confidence > best.confidence) best = line;
                    if (best.confidence >= .88f) break;
                }
            }
            out[idx] = best;
            if (best.confidence < .50f) quarterRetry.add(idx);
        }
        if (!quarterRetry.isEmpty()) {
            OcrLine[] turned = runTallBatch(runtime, model, pixels, width, height, boxes,
                    quarterRetry, inputHeight, fixedWidth, false, true);
            for (int i = 0; i < quarterRetry.size(); i++) {
                int idx = quarterRetry.get(i);
                OcrLine cand = turned[i];
                if (cand != null && cand.confidence > out[idx].confidence) out[idx] = cand;
            }
        }
    }

    private static OcrLine[] runTallBatch(OcrRuntime runtime, OcrRuntime.Graph model, int[] pixels,
                                          int width, int height, List<int[]> boxes, List<Integer> indices,
                                          int inputHeight, int fixedWidth, boolean vertical, boolean quarter) throws Exception {
        OcrLine[] results = new OcrLine[indices.size()];
        List<int[]> items = new ArrayList<>(indices.size());
        for (int i = 0; i < indices.size(); i++) {
            int idx = indices.get(i);
            int[] box = boxes.get(idx);
            int bw = Math.max(1, box[2] - box[0]);
            int bh = Math.max(1, box[3] - box[1]);
            int blocks = vertical ? Math.max(1, (int) Math.round((double) bh / bw)) : 1;
            int cw;
            if (fixedWidth > 0) cw = fixedWidth;
            else if (vertical) cw = Math.max(8, inputHeight * blocks);
            else cw = Math.max(8, (int) Math.ceil((float) inputHeight * bh / bw));
            if (cw > 4096) {
                results[i] = new OcrLine(box, " ", 0);
            } else {
                int tw = fixedWidth > 0 ? fixedWidth : Math.max(320, ((cw + 15) / 16) * 16);
                items.add(new int[]{i, idx, cw, tw, blocks});
            }
        }
        items.sort((a, b) -> Integer.compare(a[3], b[3]));
        float[] batchBuf = null;
        int pos = 0;
        while (pos < items.size()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int startW = items.get(pos)[3];
            int maxBatch = maxBatchForWidth(startW);
            int end = pos + 1;
            int maxW = startW;
            while (end < items.size() && end - pos < maxBatch) {
                int nextW = items.get(end)[3];
                if (nextW > MAX_BATCHED_WIDTH) break;
                if (nextW > startW && nextW > Math.min(startW + 96, (int) (startW * 1.30f))) break;
                if ((end - pos + 1) * nextW > BATCH_WIDTH_BUDGET) break;
                maxW = nextW;
                end++;
            }
            int batchSize = end - pos;
            if (batchSize == 1) {
                int[] it = items.get(pos);
                results[it[0]] = attempt(runtime, model, pixels, width, height,
                        boxes.get(it[1]), false, vertical, quarter, it[4]);
            } else {
                int plane = 3 * inputHeight * maxW;
                int needed = batchSize * plane;
                if (batchBuf == null || batchBuf.length < needed) batchBuf = new float[needed];
                else Arrays.fill(batchBuf, 0, needed, 0f);
                for (int b = 0; b < batchSize; b++) {
                    int[] it = items.get(pos + b);
                    OcrTensor.recognitionInto(batchBuf, b * plane, pixels, width, height,
                            boxes.get(it[1]), maxW, inputHeight, it[2],
                            false, vertical, quarter, it[4], false);
                }
                try {
                    CtcDecoder.Result[] decoded = runtime.runCtc(model, batchBuf, needed,
                            new long[]{batchSize, 3, inputHeight, maxW});
                    for (int b = 0; b < batchSize; b++) {
                        int[] it = items.get(pos + b);
                        results[it[0]] = new OcrLine(boxes.get(it[1]), decoded[b].text, decoded[b].confidence);
                    }
                } catch (OrtException batchUnsupported) {
                    for (int b = 0; b < batchSize; b++) {
                        int[] it = items.get(pos + b);
                        results[it[0]] = attempt(runtime, model, pixels, width, height,
                                boxes.get(it[1]), false, vertical, quarter, it[4]);
                    }
                }
            }
            pos = end;
        }
        return results;
    }

    private static int maxBatchForWidth(int width) {
        if (width <= 320) return MAX_REC_BATCH;
        if (width <= 640) return 8;
        if (width <= 1280) return 4;
        if (width <= MAX_BATCHED_WIDTH) return 2;
        return 1;
    }

    private static List<OcrLine> filterGeneralLines(List<OcrLine> lines) {
        List<OcrLine> kept = new ArrayList<>(lines.size());
        for (OcrLine line : lines) {
            if (line == null || line.text == null || line.text.trim().isEmpty() || line.confidence < .65f) continue;
            kept.add(line);
        }
        return kept;
    }

    private static boolean isSatisfied(List<OcrLine> lines) {
        double score = 0, weight = 0, lowWeight = 0;
        for (OcrLine line : lines) {
            if (line == null) continue;
            double importance = Math.sqrt(Math.max(1, line.width()));
            float confidence = quality(line);
            score += confidence * importance;
            weight += importance;
            if (confidence < .72f) lowWeight += importance;
        }
        return score / Math.max(1.0, weight) >= .88 && lowWeight <= weight * .10;
    }

    private static double averageQuality(List<OcrLine> lines) {
        if (lines.isEmpty()) return 0;
        double sum = 0;
        for (OcrLine line : lines) if (line != null) sum += quality(line);
        return sum / lines.size();
    }

    private static int countKanaLines(List<OcrLine> lines) {
        int count = 0;
        for (OcrLine line : lines) {
            if (line == null || line.text == null || line.confidence < .75f) continue;
            if (hasKana(line.text)) count++;
        }
        return count;
    }

    private static boolean hasKana(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x3040 && c <= 0x30FF) return true;
        }
        return false;
    }

    private static boolean hasKanaOrHan(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0x4E00 && c <= 0x9FFF)) return true;
        }
        return false;
    }

    private static boolean hasHangul(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7AF) return true;
        }
        return false;
    }

    private static boolean hasLatinLetters(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= 0x00C0 && c <= 0x024F))
                return true;
        }
        return false;
    }

    static float orientationInvertedProbability(float p0, float p1) {
        if (p0 >= -1e-4f && p1 >= -1e-4f && p0 <= 1.0001f && p1 <= 1.0001f
                && Math.abs(p0 + p1 - 1f) < 1e-2f) {
            return Math.max(0f, Math.min(1f, p1));
        }
        float margin = p0 - p1;
        return margin > 30f ? 0f : 1f / (1f + (float) Math.exp(margin));
    }

    private static boolean[] classifyOrientation(OcrRuntime runtime, int[] pixels, int width, int height,
                                                 List<int[]> boxes) throws Exception {
        boolean[] upsideDown = new boolean[boxes.size()];
        OcrRuntime.Graph classifier = runtime.classifier();
        if (classifier == null || boxes.isEmpty()) return upsideDown;
        int clsH = classifier.height(80);
        int clsW = classifier.width() > 0 ? classifier.width() : 160;

        List<Integer> preferred = new ArrayList<>(boxes.size());
        List<Integer> fallback = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) {
            int[] b = boxes.get(i);
            int bw = b[2] - b[0], bh = b[3] - b[1];
            if (bw >= bh) {
                if (bh >= 14 && bw * 2 >= bh * 3 && bw <= bh * 12) preferred.add(i);
                else fallback.add(i);
            }
        }
        if (preferred.isEmpty() && fallback.isEmpty()) return upsideDown;

        preferred.sort((a, b) -> Double.compare(probeScore(boxes.get(b)), probeScore(boxes.get(a))));
        fallback.sort((a, b) -> Integer.compare(
                boxes.get(b)[2] - boxes.get(b)[0], boxes.get(a)[2] - boxes.get(a)[0]));
        List<Integer> probes = new ArrayList<>(4);
        for (int i = 0; i < preferred.size() && probes.size() < 4; i++) probes.add(preferred.get(i));
        for (int i = 0; i < fallback.size() && probes.size() < 4; i++) probes.add(fallback.get(i));

        int probeCount = probes.size();
        float[] probeScores = runOrientationBatch(runtime, classifier, pixels, width, height, boxes, probes, clsW, clsH);
        boolean anyInvertedHint = false;
        for (int k = 0; k < probeCount; k++) {
            if (probeScores[k] >= .90f) upsideDown[probes.get(k)] = true;
            if (probeScores[k] >= .60f) anyInvertedHint = true;
        }
        int totalHoriz = preferred.size() + fallback.size();
        if (!anyInvertedHint || totalHoriz <= probeCount) return upsideDown;

        List<Integer> remaining = new ArrayList<>(totalHoriz);
        boolean[] probed = new boolean[boxes.size()];
        for (int idx : probes) probed[idx] = true;
        for (int i = 0; i < boxes.size(); i++) {
            if (probed[i]) continue;
            int[] b = boxes.get(i);
            if ((b[3] - b[1]) > (b[2] - b[0]) * 3 / 2) continue;
            remaining.add(i);
        }

        for (int start = 0; start < remaining.size(); start += MAX_CLS_BATCH) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int end = Math.min(remaining.size(), start + MAX_CLS_BATCH);
            List<Integer> chunk = remaining.subList(start, end);
            float[] scores = runOrientationBatch(runtime, classifier, pixels, width, height, boxes, chunk, clsW, clsH);
            for (int k = 0; k < chunk.size(); k++) {
                if (scores[k] >= .90f) upsideDown[chunk.get(k)] = true;
            }
        }
        return upsideDown;
    }

    private static double probeScore(int[] box) {
        int bw = box[2] - box[0], bh = Math.max(1, box[3] - box[1]);
        double aspect = bw / (double) bh;
        double aspectFit = 1.0 / (1.0 + Math.abs(Math.log(aspect / 4.0)));
        return aspectFit * Math.min(400.0, bw);
    }

    private static float[] runOrientationBatch(OcrRuntime runtime, OcrRuntime.Graph classifier,
                                               int[] pixels, int width, int height, List<int[]> boxes,
                                               List<Integer> indices, int clsW, int clsH) throws Exception {
        int n = indices.size();
        float[] scores = new float[n];
        int plane = 3 * clsH * clsW;
        if (n >= 2 && classifier.supportsBatch()) {
            float[] batch = new float[n * plane];
            for (int i = 0; i < n; i++) {
                OcrTensor.recognitionInto(batch, i * plane, pixels, width, height, boxes.get(indices.get(i)),
                        clsW, clsH, clsW, false, false, false, 0, false);
            }
            try {
                long[][] shape = new long[1][];
                float[] out = runtime.run(classifier.session, classifier.inputName, batch,
                        new long[]{n, 3, clsH, clsW}, shape);
                int stride = out.length / n;
                if (stride >= 2) {
                    for (int i = 0; i < n; i++) {
                        scores[i] = orientationInvertedProbability(out[i * stride], out[i * stride + 1]);
                    }
                    return scores;
                }
            } catch (OrtException ignored) { }
        }
        for (int i = 0; i < n; i++) {
            float[] input = OcrTensor.recognition(pixels, width, height, boxes.get(indices.get(i)),
                    clsW, clsH, clsW, false, false, false, 0, false);
            long[][] shape = new long[1][];
            float[] out = runtime.run(classifier.session, classifier.inputName, input,
                    new long[]{1, 3, clsH, clsW}, shape);
            if (out.length >= 2) {
                scores[i] = orientationInvertedProbability(out[0], out[1]);
            }
        }
        return scores;
    }

    private static OcrLine recognizeLine(OcrRuntime runtime, OcrRuntime.Graph model, String modelLanguage,
                                         int[] pixels, int width, int height, int[] box,
                                         boolean upsideDown) throws Exception {
        boolean tall = (box[3] - box[1]) > (box[2] - box[0]) * 3 / 2;
        if (!tall) return attempt(runtime, model, pixels, width, height, box, upsideDown, false, false, 1);
        int ratio = Math.max(1, (int) Math.round((double) (box[3] - box[1]) / Math.max(1, box[2] - box[0])));
        int alt = Math.max(1, (int) Math.round((box[3] - box[1]) / Math.max(1.0, (box[2] - box[0]) * 1.4)));
        if (ENGLISH.equals(modelLanguage)) {
            OcrLine best = attempt(runtime, model, pixels, width, height, box, upsideDown, false, true, 1);
            if (best.confidence >= .85f) return best;
            int[] candidates = {ratio, alt};
            for (int i = 0; i < candidates.length; i++) {
                int blocks = candidates[i];
                if (i > 0 && blocks == candidates[0]) continue;
                OcrLine line = attempt(runtime, model, pixels, width, height, box, upsideDown, true, false, blocks);
                if (line.confidence > best.confidence) best = line;
                if (best.confidence >= .88f) return best;
            }
            return best;
        }
        int[] candidates = {ratio, ratio + 1, ratio + 2, alt};
        OcrLine best = new OcrLine(box, "", 0);
        for (int i = 0; i < candidates.length; i++) {
            int blocks = candidates[i];
            if (i == 2 && ratio >= 3 && best.confidence < .30f) continue;
            boolean dup = false;
            for (int j = 0; j < i; j++) if (candidates[j] == blocks) { dup = true; break; }
            if (dup) continue;
            OcrLine line = attempt(runtime, model, pixels, width, height, box, upsideDown, true, false, blocks);
            if (line.confidence > best.confidence) best = line;
            if (best.confidence >= .88f) return best;
        }
        if (best.confidence >= .5f) return best;
        OcrLine turned = attempt(runtime, model, pixels, width, height, box, upsideDown, false, true, 1);
        return turned.confidence > best.confidence ? turned : best;
    }

    private static OcrLine attempt(OcrRuntime runtime, OcrRuntime.Graph model, int[] pixels, int width, int height,
                                   int[] box, boolean upsideDown, boolean vertical, boolean quarter, int blocks) throws Exception {
        int inputHeight = model.height(48);
        int fixedWidth = model.width();
        int contentWidth;
        if (fixedWidth > 0) {
            contentWidth = fixedWidth;
        } else if (vertical) {
            contentWidth = Math.max(8, inputHeight * blocks);
        } else if (quarter) {
            contentWidth = Math.max(8, (int) Math.ceil((float) inputHeight * (box[3] - box[1]) / (box[2] - box[0])));
        } else {
            contentWidth = Math.max(8, (int) Math.ceil((float) inputHeight * (box[2] - box[0]) / (box[3] - box[1])));
        }
        if (contentWidth > 4096) return new OcrLine(box, " ", 0);
        int tensorWidth = fixedWidth > 0 ? fixedWidth : Math.max(320, contentWidth);
        float[] input = OcrTensor.recognition(pixels, width, height, box, tensorWidth, inputHeight, contentWidth,
                upsideDown && !vertical && !quarter, vertical, quarter, blocks, false);
        CtcDecoder.Result[] decoded = runtime.runCtc(model, input, input.length,
                new long[]{1, 3, inputHeight, tensorWidth});
        return new OcrLine(box, decoded[0].text, decoded[0].confidence);
    }

    private static List<OcrLine> recognizeMangaFromBoxes(OcrRuntime runtime, int[] pixels, int width, int height,
                                                         List<int[]> boxes) throws Exception {
        if (boxes == null || boxes.isEmpty()) return Collections.emptyList();
        OcrRuntime.Graph model = runtime.mangaRecognizer();
        if (model == null || model.alphabet == null) return Collections.emptyList();
        int inputHeight = model.height(48);
        int fixedWidth = model.width();

        List<int[]> items = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) {
            int[] box = boxes.get(i);
            boolean vertical = (box[3] - box[1]) > (box[2] - box[0]);
            int spanWidth = vertical ? box[3] - box[1] : box[2] - box[0];
            int spanHeight = vertical ? box[2] - box[0] : box[3] - box[1];
            int contentWidth = fixedWidth > 0 ? fixedWidth
                    : Math.max(16, (int) Math.round(48.0 * spanWidth / Math.max(1, spanHeight)));
            if (contentWidth > 4096) continue;
            int tensorWidth = fixedWidth > 0 ? fixedWidth : ((contentWidth + 15) / 16) * 16;
            items.add(new int[]{i, contentWidth, tensorWidth, vertical ? 1 : 0});
        }
        items.sort((a, b) -> Integer.compare(a[2], b[2]));

        List<OcrLine> lines = new ArrayList<>(items.size());
        boolean canBatch = model.supportsBatch();
        float[] batchBuf = null;
        int pos = 0;
        while (pos < items.size()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int startW = items.get(pos)[2];
            int maxBatch = maxBatchForWidth(startW);
            int end = pos + 1;
            int maxW = startW;
            if (canBatch) {
                while (end < items.size() && end - pos < maxBatch) {
                    int nextW = items.get(end)[2];
                    if (nextW > MAX_BATCHED_WIDTH) break;
                    if (nextW > startW && nextW > Math.min(startW + 64, (int) (startW * 1.35f))) break;
                    if ((end - pos + 1) * nextW > BATCH_WIDTH_BUDGET) break;
                    maxW = nextW;
                    end++;
                }
            }
            int batchSize = end - pos;
            boolean batchDone = false;
            if (batchSize >= 2) {
                int plane = 3 * inputHeight * maxW;
                int needed = batchSize * plane;
                if (batchBuf == null || batchBuf.length < needed) batchBuf = new float[needed];
                else Arrays.fill(batchBuf, 0, needed, 0f);
                for (int b = 0; b < batchSize; b++) {
                    int[] item = items.get(pos + b);
                    OcrTensor.recognitionInto(batchBuf, b * plane, pixels, width, height,
                            boxes.get(item[0]), maxW, inputHeight, item[1],
                            false, false, false, 0, item[3] != 0);
                }
                try {
                    CtcDecoder.Result[] decoded = runtime.runCtc(model, batchBuf, needed,
                            new long[]{batchSize, 3, inputHeight, maxW});
                    for (int b = 0; b < batchSize; b++) {
                        int[] box = boxes.get(items.get(pos + b)[0]);
                        if (keepMangaLine(decoded[b].text, decoded[b].confidence)) {
                            lines.add(new OcrLine(box, decoded[b].text, decoded[b].confidence));
                        }
                    }
                    batchDone = true;
                } catch (OrtException ignored) { }
            }
            if (!batchDone) {
                for (int b = 0; b < batchSize; b++) {
                    int[] item = items.get(pos + b);
                    int[] box = boxes.get(item[0]);
                    float[] tensor = OcrTensor.recognition(pixels, width, height, box, item[1], inputHeight,
                            item[1], false, false, false, 0, item[3] != 0);
                    CtcDecoder.Result[] decoded = runtime.runCtc(model, tensor, tensor.length,
                            new long[]{1, 3, inputHeight, item[1]});
                    if (keepMangaLine(decoded[0].text, decoded[0].confidence)) {
                        lines.add(new OcrLine(box, decoded[0].text, decoded[0].confidence));
                    }
                }
            }
            pos = end;
        }
        int vertical = 0;
        for (OcrLine line : lines) if (line.height() > line.width()) vertical++;
        if (vertical * 2 > lines.size()) lines.sort(OcrGrouping.COLUMN_ORDER);
        return lines;
    }

    static boolean keepMangaLine(String text, float confidence) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return false;
        if (confidence < .60f) return false;
        if (trimmed.codePointCount(0, trimmed.length()) == 1 && confidence < .78f) return false;
        return true;
    }

    private static float quality(OcrLine line) {
        if (line == null || line.confidence <= 0) return 0;
        return line.confidence * (.6f + .4f * OcrGrouping.coverage(line.text, line.width(), line.height()));
    }

    private static String languageLabel(String language) {
        if (JAPANESE.equals(language)) return "日语";
        if (ENGLISH.equals(language)) return "英语";
        return "韩语";
    }

    static String label(String language) {
        if (AUTO.equals(language)) return "自动";
        return languageLabel(language);
    }
}
