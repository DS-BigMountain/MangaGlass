package com.mangaglass.app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class DbPostProcessor {
    private static final int MAX_BOXES = 512;
    private static final int MAX_COLLECTED_COMPONENTS = 1500;

    static final class Params {
        final float threshold, minAverage, unclip;
        final int minPixels;
        Params(float threshold, float minAverage, float unclip, int minPixels) {
            this.threshold = threshold; this.minAverage = minAverage; this.unclip = unclip; this.minPixels = minPixels;
        }
        static final Params GENERAL = new Params(.3f, .48f, 1.6f, 4);
        static final Params MANGA = new Params(.15f, .25f, 1.4f, 4);
    }

    private static final class Component {
        final int[] rect;
        final int[] raw;
        final double salience;

        Component(int[] rect, int[] raw, double salience) {
            this.rect = rect;
            this.raw = raw;
            this.salience = salience;
        }
    }

    private DbPostProcessor() {}

    static List<int[]> boxes(float[] map, int mapWidth, int mapHeight, int imageWidth, int imageHeight, Params params) {
        return boxes(map, mapWidth, mapHeight, imageWidth, imageHeight, params, null);
    }

    static List<int[]> boxes(float[] map, int mapWidth, int mapHeight, int imageWidth, int imageHeight,
                             Params params, OcrGrouping.Pixels pixels) {
        if (mapWidth <= 0 || mapHeight <= 0 || (long) mapWidth * mapHeight > 4096L * 4096L)
            throw new IllegalArgumentException("检测模型输出无效");
        int totalCells = mapWidth * mapHeight;
        byte[] seen = new byte[totalCells];
        int[] queue = new int[totalCells];
        boolean packCoords = mapWidth <= 65535 && mapHeight <= 65535;
        List<Component> collected = new ArrayList<>();
        float threshold = params.threshold;
        float scaleX = imageWidth / (float) mapWidth;
        float scaleY = imageHeight / (float) mapHeight;

        outer:
        for (int sy = 0; sy < mapHeight; sy++) {
            int rowBase = sy * mapWidth;
            for (int sx = 0; sx < mapWidth; sx++) {
                int start = rowBase + sx;
                if (seen[start] != 0 || map[start] < threshold) continue;
                int head = 0, tail = 1;
                queue[0] = packCoords ? ((sy << 16) | sx) : start;
                seen[start] = 1;
                int l = sx, r = sx, t = sy, b = sy;
                double score = 0;
                while (head < tail) {
                    int packed = queue[head++];
                    int x, y;
                    if (packCoords) {
                        x = packed & 0xFFFF;
                        y = packed >>> 16;
                    } else {
                        x = packed % mapWidth;
                        y = packed / mapWidth;
                    }
                    if (x < l) l = x;
                    if (x > r) r = x;
                    if (y < t) t = y;
                    if (y > b) b = y;
                    score += map[y * mapWidth + x];
                    int yMin = y > 0 ? y - 1 : 0;
                    int yMax = y + 1 < mapHeight ? y + 1 : mapHeight - 1;
                    int xMin = x > 0 ? x - 1 : 0;
                    int xMax = x + 1 < mapWidth ? x + 1 : mapWidth - 1;
                    for (int ny = yMin; ny <= yMax; ny++) {
                        int nRow = ny * mapWidth;
                        for (int nx = xMin; nx <= xMax; nx++) {
                            int next = nRow + nx;
                            if (seen[next] == 0 && map[next] >= threshold) {
                                seen[next] = 1;
                                queue[tail++] = packCoords ? ((ny << 16) | nx) : next;
                            }
                        }
                    }
                }
                double avgScore = score / tail;
                if (tail < params.minPixels || avgScore < params.minAverage || b - t < 1 || r - l < 1) continue;
                float pad = tail * params.unclip / (2f * ((r - l + 1) + (b - t + 1)));
                int[] rect = {
                        (int) Math.floor((l - pad) * scaleX),
                        (int) Math.floor((t - pad) * scaleY),
                        (int) Math.ceil((r + 1 + pad) * scaleX),
                        (int) Math.ceil((b + 1 + pad) * scaleY)};
                rect[0] = Math.max(0, rect[0]); rect[1] = Math.max(0, rect[1]);
                rect[2] = Math.min(imageWidth, rect[2]); rect[3] = Math.min(imageHeight, rect[3]);
                if (rect[2] - rect[0] < 3 || rect[3] - rect[1] < 5) continue;
                int[] raw = {
                        clamp((int) Math.floor((double) l * imageWidth / mapWidth), rect[0], rect[2]),
                        clamp((int) Math.floor((double) t * imageHeight / mapHeight), rect[1], rect[3]),
                        clamp((int) Math.ceil((double) (r + 1) * imageWidth / mapWidth), rect[0], rect[2]),
                        clamp((int) Math.ceil((double) (b + 1) * imageHeight / mapHeight), rect[1], rect[3])};
                double salience = (double) (rect[2] - rect[0]) * (rect[3] - rect[1]) * avgScore;
                collected.add(new Component(rect, raw, salience));
                if (collected.size() >= MAX_COLLECTED_COMPONENTS) break outer;
            }
        }

        if (collected.size() > MAX_BOXES) {
            collected.sort((a, b) -> Double.compare(b.salience, a.salience));
            collected = new ArrayList<>(collected.subList(0, MAX_BOXES));
        }
        List<int[]> boxes = new ArrayList<>(collected.size());
        List<int[]> rawBoxes = new ArrayList<>(collected.size());
        for (Component c : collected) {
            boxes.add(c.rect);
            rawBoxes.add(c.raw);
        }
        splitTouchingNeighbours(boxes, rawBoxes);
        if (pixels != null) {
            boxes = splitWideHorizontalBoxes(boxes, pixels, imageWidth, imageHeight);
        }
        boxes.sort(Comparator.comparingInt((int[] box) -> box[1]).thenComparingInt(box -> box[0]));
        return boxes;
    }

    private static void splitTouchingNeighbours(List<int[]> boxes, List<int[]> rawBoxes) {
        int n = boxes.size();
        if (n < 2) return;
        int[][] original = new int[n][];
        for (int i = 0; i < n; i++) original[i] = boxes.get(i).clone();
        for (int i = 0; i < n; i++) {
            int[] a = original[i];
            int wA = a[2] - a[0], hA = a[3] - a[1];
            int centreA = (a[1] + a[3]) / 2;
            int[] rawA = rawBoxes.get(i);
            int[] target = boxes.get(i);
            for (int j = 0; j < n; j++) {
                if (i == j) continue;
                int[] b = original[j];
                if (a[2] <= b[0] - 1 || b[2] <= a[0] - 1) continue;
                if (a[3] <= b[1] || b[3] <= a[1]) continue;
                int wB = b[2] - b[0], hB = b[3] - b[1];
                int overlapX = Math.min(a[2], b[2]) - Math.max(a[0], b[0]);
                int overlapY = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
                int centreB = (b[1] + b[3]) / 2, deltaY = centreB - centreA;
                if (overlapX >= Math.min(wA, wB) * .5f
                        && Math.min(hA, hB) >= Math.max(hA, hB) * .45f
                        && Math.abs(deltaY) >= Math.min(hA, hB) * .5f) {
                    if (a[3] > b[1] && b[3] > a[1]) {
                        int split = (centreA + centreB) / 2;
                        if (deltaY > 0) {
                            int value = Math.min(target[3], split);
                            if (value > target[1]) target[3] = value;
                        } else {
                            int value = Math.max(target[1], split);
                            if (value < target[3]) target[1] = value;
                        }
                    }
                }
                if (overlapY >= Math.min(hA, hB) * .45f
                        && Math.abs(deltaY) <= Math.min(hA, hB) * .55f) {
                    int[] rawB = rawBoxes.get(j);
                    if (rawA[2] <= rawB[0] && a[2] > b[0] - 1) {
                        int splitX = (rawA[2] + rawB[0]) / 2;
                        if (splitX > target[0] + 3) target[2] = Math.min(target[2], splitX);
                    } else if (rawB[2] <= rawA[0] && b[2] > a[0] - 1) {
                        int splitX = (rawB[2] + rawA[0] + 1) / 2;
                        if (splitX < target[2] - 3) target[0] = Math.max(target[0], splitX);
                    }
                }
            }
        }
    }

    static List<int[]> splitWideHorizontalBoxes(List<int[]> boxes, OcrGrouping.Pixels pixels,
                                                int imageWidth, int imageHeight) {
        if (pixels == null || imageWidth <= 0 || imageHeight <= 0) return boxes;
        List<int[]> splitBoxes = new ArrayList<>(boxes.size());
        int[] hist = new int[4096];
        int[] touched = new int[4096];
        for (int[] rect : boxes) {
            int bw = rect[2] - rect[0], bh = rect[3] - rect[1];
            if (bh < 10 || bh > 72 || bw <= bh * 2) {
                splitBoxes.add(rect);
                continue;
            }
            int touchedCount = 0;
            int totalSampled = 0;
            for (int y = rect[1]; y < rect[3]; y++) {
                for (int x = rect[0]; x < rect[2]; x++) {
                    int c = pixels.at(x, y);
                    int key = (((c >> 20) & 15) << 8) | (((c >> 12) & 15) << 4) | ((c >> 4) & 15);
                    if (hist[key] == 0) touched[touchedCount++] = key;
                    hist[key]++;
                    totalSampled++;
                }
            }
            int mode = 0;
            int modeCount = -1;
            for (int t = 0; t < touchedCount; t++) {
                int k = touched[t];
                int cnt = hist[k];
                if (cnt > modeCount || (cnt == modeCount && k < mode)) {
                    modeCount = cnt;
                    mode = k;
                }
                hist[k] = 0;
            }
            if (totalSampled == 0) {
                splitBoxes.add(rect);
                continue;
            }
            int br = ((mode >> 8) & 15) * 16 + 8;
            int bg = ((mode >> 4) & 15) * 16 + 8;
            int bb = (mode & 15) * 16 + 8;
            int y0 = Math.min(rect[3] - 1, rect[1] + Math.max(1, bh / 8));
            int y1 = Math.max(y0 + 1, rect[3] - Math.max(1, bh / 8));
            int[] colInk = new int[bw];
            for (int x = 0; x < bw; x++) {
                int sx = rect[0] + x;
                int ink = 0, minDiff = 999, maxDiff = 0;
                for (int sy = y0; sy < y1; sy++) {
                    int c = pixels.at(sx, sy);
                    int d = Math.abs(((c >> 16) & 255) - br)
                            + Math.abs(((c >> 8) & 255) - bg)
                            + Math.abs((c & 255) - bb);
                    if (d >= 56) ink++;
                    if (d < minDiff) minDiff = d;
                    if (d > maxDiff) maxDiff = d;
                }
                boolean uniformVerticalLine = (y1 - y0 >= 8) && (maxDiff - minDiff <= 24) && maxDiff < 160;
                colInk[x] = uniformVerticalLine ? 0 : ink;
            }
            for (int x = 3; x + 4 < bw; x++) {
                if (colInk[x] > 0 && colInk[x - 1] == 0 && colInk[x - 2] == 0 && colInk[x - 3] == 0) {
                    int run = 1;
                    while (x + run < bw && colInk[x + run] > 0 && run <= 3) run++;
                    if (run <= 2 && x + run + 2 < bw && colInk[x + run] == 0
                            && colInk[x + run + 1] == 0 && colInk[x + run + 2] == 0) {
                        for (int k = 0; k < run; k++) colInk[x + k] = 0;
                    }
                }
            }
            int minSplitGap = Math.max(16, Math.round(bh * 1.15f));
            List<int[]> segments = new ArrayList<>();
            int segStart = -1, gapStart = -1;
            for (int x = 0; x < bw; x++) {
                if (colInk[x] > 0) {
                    if (segStart < 0) {
                        segStart = x;
                    } else if (gapStart >= 0 && x - gapStart >= minSplitGap) {
                        if (gapStart - segStart >= 4 && segments.size() + 1 < 8) {
                            segments.add(new int[]{segStart, gapStart});
                            segStart = x;
                        }
                    }
                    gapStart = -1;
                } else if (segStart >= 0 && gapStart < 0) {
                    gapStart = x;
                }
            }
            if (segStart >= 0) {
                int segEnd = gapStart >= 0 ? gapStart : bw;
                if (segEnd - segStart >= 4) segments.add(new int[]{segStart, segEnd});
            }
            if (segments.size() <= 1) {
                splitBoxes.add(rect);
            } else {
                int padX = Math.max(2, bh / 5);
                for (int s = 0; s < segments.size(); s++) {
                    int leftLimit = s == 0 ? 0 : (segments.get(s - 1)[1] + segments.get(s)[0]) / 2;
                    int rightLimit = s + 1 == segments.size() ? bw : (segments.get(s)[1] + segments.get(s + 1)[0]) / 2;
                    int subLeft = rect[0] + Math.max(leftLimit, segments.get(s)[0] - padX);
                    int subRight = rect[0] + Math.min(rightLimit, segments.get(s)[1] + padX);
                    if (subRight - subLeft >= 4 && splitBoxes.size() < MAX_BOXES)
                        splitBoxes.add(new int[]{subLeft, rect[1], subRight, rect[3]});
                }
            }
        }
        return splitBoxes;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
