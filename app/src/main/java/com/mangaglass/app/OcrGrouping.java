package com.mangaglass.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

final class OcrGrouping {
    interface Pixels { int at(int x, int y); }
    private static final String PASSAGE_MARKERS = "◆◇●○◎■□▲△▼▽※【";
    private static final String LIST_MARKERS = "・•·‣◦▪▫★☆◆◇●○◎■□▲△▼▽※";
    private static final String[] SENTENCE_CLOSERS = {
            "。", "！", "？", "：", "”", "」", "』", "؟", "؛", "۔", "।", "॥"
    };

    static final class Scratch {
        final int[] bins = new int[4096];
        final int[] touched = new int[4096];
        final int[] ring = new int[4096];
        final int[] ringTouched = new int[4096];
        final int[] fgCount = new int[4096];
        final int[] fgTouched = new int[4096];
        final int[] fgR = new int[4096];
        final int[] fgG = new int[4096];
        final int[] fgB = new int[4096];
        final int[] bgCounts = new int[4096];
        final int[] bgTouched = new int[4096];
        final int[] bgSumR = new int[4096];
        final int[] bgSumG = new int[4096];
        final int[] bgSumB = new int[4096];
    }

    static final class LineAppearance {
        boolean hasInk;
        int bgR, bgG, bgB;
        int inkR, inkG, inkB;
        int inkChroma() {
            int max = Math.max(inkR, Math.max(inkG, inkB));
            int min = Math.min(inkR, Math.min(inkG, inkB));
            return max - min;
        }
    }

    private OcrGrouping() {}

    static int[] tighten(int[] rect, Pixels pixels, int width, int height) {
        return tighten(rect, pixels, width, height, new Scratch());
    }

    static int[] tighten(int[] rect, Pixels pixels, int width, int height, Scratch scratch) {
        int[] source = clip(rect, width, height);
        if (!OcrRegion.valid(source) || pixels == null) return source;
        int boxW = source[2] - source[0];
        int boxH = source[3] - source[1];
        int chunkW = boxW > 128 ? 96 : boxW;
        int chunks = Math.max(1, (boxW + chunkW - 1) / chunkW);
        int[] chunkR = new int[chunks], chunkG = new int[chunks], chunkB = new int[chunks];
        int[] colors = scratch.bins;
        int[] touched = scratch.touched;
        int[] ring = scratch.ring;
        int[] ringTouched = scratch.ringTouched;
        for (int c = 0; c < chunks; c++) {
            int x0 = source[0] + c * chunkW;
            int x1 = Math.min(source[2], x0 + chunkW);
            int touchedCount = 0;
            int count = 0;
            for (int y = source[1]; y < source[3]; y++) {
                for (int x = x0; x < x1; x++) {
                    int k = bin12(pixels.at(x, y));
                    if (colors[k] == 0) touched[touchedCount++] = k;
                    colors[k]++;
                    count++;
                }
            }
            int mode = 0;
            int modeCount = -1;
            for (int i = 0; i < touchedCount; i++) {
                int k = touched[i];
                int cnt = colors[k];
                if (cnt > modeCount || (cnt == modeCount && k < mode)) {
                    modeCount = cnt;
                    mode = k;
                }
                colors[k] = 0;
            }
            if (count == 0) return source;
            int r = ((mode >> 8) & 15) * 16 + 8;
            int g = ((mode >> 4) & 15) * 16 + 8;
            int b = (mode & 15) * 16 + 8;
            if (modeCount < count * .45) {
                int ringTouchedCount = 0;
                int ringCount = 0;
                int rx0 = Math.max(0, x0 - 2), rx1 = Math.min(width, x1 + 2);
                int ry0 = Math.max(0, source[1] - 2), ry1 = Math.min(height, source[3] + 2);
                for (int y = ry0; y < ry1; y++) {
                    for (int x = rx0; x < rx1; x++) {
                        if (x >= x0 && x < x1 && y >= source[1] && y < source[3]) {
                            x = x1 - 1;
                            continue;
                        }
                        int k = bin12(pixels.at(x, y));
                        if (ring[k] == 0) ringTouched[ringTouchedCount++] = k;
                        ring[k]++;
                        ringCount++;
                    }
                }
                int ringMode = 0;
                int ringModeCount = -1;
                for (int i = 0; i < ringTouchedCount; i++) {
                    int k = ringTouched[i];
                    int cnt = ring[k];
                    if (cnt > ringModeCount || (cnt == ringModeCount && k < ringMode)) {
                        ringModeCount = cnt;
                        ringMode = k;
                    }
                    ring[k] = 0;
                }
                if (ringCount >= 8 && ringModeCount >= ringCount * .45) {
                    r = ((ringMode >> 8) & 15) * 16 + 8;
                    g = ((ringMode >> 4) & 15) * 16 + 8;
                    b = (ringMode & 15) * 16 + 8;
                }
            }
            chunkR[c] = r; chunkG[c] = g; chunkB[c] = b;
        }
        int[] rowPixels = new int[boxH];
        int[] rowMaxRun = new int[boxH];
        int[] rowLeft = new int[boxH];
        int[] rowRight = new int[boxH];
        boolean[] ruleCandidate = new boolean[boxH];
        int minPixels = Math.max(2, boxW / 500);
        int ruleRunLimit = Math.max(24, (int) (boxW * .55));
        for (int row = 0; row < boxH; row++) {
            int y = source[1] + row;
            int cnt = 0, l = source[2], rr = source[0];
            int currentRun = 0, maxRun = 0;
            for (int x = source[0]; x < source[2]; x++) {
                int c = (x - source[0]) / chunkW;
                int color = pixels.at(x, y);
                int delta = Math.abs(((color >> 16) & 255) - chunkR[c])
                        + Math.abs(((color >> 8) & 255) - chunkG[c])
                        + Math.abs((color & 255) - chunkB[c]);
                if (delta > 78) {
                    cnt++;
                    currentRun++;
                    if (currentRun > maxRun) maxRun = currentRun;
                    if (x < l) l = x;
                    if (x + 1 > rr) rr = x + 1;
                } else {
                    currentRun = 0;
                }
            }
            rowPixels[row] = cnt;
            rowMaxRun[row] = maxRun;
            rowLeft[row] = l;
            rowRight[row] = rr;
            ruleCandidate[row] = boxW >= 32 && maxRun > ruleRunLimit;
        }
        boolean[] isRule = new boolean[boxH];
        int rIdx = 0;
        while (rIdx < boxH) {
            if (!ruleCandidate[rIdx]) { rIdx++; continue; }
            int rStart = rIdx;
            while (rIdx < boxH && ruleCandidate[rIdx]) rIdx++;
            if (rIdx - rStart <= 3) {
                for (int k = rStart; k < rIdx; k++) isRule[k] = true;
            }
        }
        int[] ink = {source[2], source[3], source[0], source[1]};
        for (int row = 0; row < boxH; row++) {
            int y = source[1] + row;
            int cnt = rowPixels[row];
            if (!isRule[row] && cnt >= minPixels && (cnt < boxW * .88 || rowMaxRun[row] > ruleRunLimit)) {
                ink[0] = Math.min(ink[0], rowLeft[row]);
                ink[2] = Math.max(ink[2], rowRight[row]);
                ink[1] = Math.min(ink[1], y);
                ink[3] = y + 1;
            }
        }
        if (!OcrRegion.valid(ink) || ink[3] - ink[1] < 3) return source;
        ink[0] = source[0];
        ink[2] = source[2];
        float share = (ink[3] - ink[1]) / (float) boxH;
        if (share > .92f || share < .3f) return source;
        return ink;
    }

    static List<OcrRegion> group(List<OcrLine> input, Pixels pixels, int width, int height) {
        return group(input, pixels, width, height, new Scratch());
    }

    static List<OcrRegion> group(List<OcrLine> input, Pixels pixels, int width, int height, Scratch scratch) {
        if (width <= 0 || height <= 0) return Collections.emptyList();
        List<OcrLine> lines = new ArrayList<>();
        for (OcrLine line : input) {
            int[] rect = clip(line.rect, width, height);
            if (!OcrRegion.valid(rect) || line.text == null || line.text.isEmpty()) continue;
            lines.add(new OcrLine(rect, line.text, line.confidence));
        }
        removeRedundant(lines);
        boolean allUnread = true;
        for (OcrLine line : lines) {
            if (!isUnreadText(line.text)) { allUnread = false; break; }
        }
        Map<OcrLine, LineAppearance> appCache = new IdentityHashMap<>(lines.size() * 2);
        joinFragments(lines, pixels, width, height, allUnread, appCache, scratch);
        boolean columnPage = isColumnPage(lines);
        lines.sort(columnPage ? COLUMN_ORDER : ROW_ORDER);
        List<OcrRegion> regions = groupParagraphs(lines, pixels, width, height, columnPage, appCache, scratch);
        if (columnPage || hasMultipleVerticalStrips(regions)) {
            absorbFuriganaStrips(regions);
            joinStrips(regions, pixels, width, height, scratch);
        }
        markVerticalRegions(regions, columnPage);
        for (int i = 0; i < regions.size(); i++) regions.get(i).id = i + 1;
        return regions;
    }

    private static boolean hasMultipleVerticalStrips(List<OcrRegion> regions) {
        int count = 0;
        for (OcrRegion r : regions) if (isStrip(r) && ++count >= 2) return true;
        return false;
    }

    private static void absorbFuriganaStrips(List<OcrRegion> regions) {
        if (regions.size() < 2) return;
        boolean[] drop = new boolean[regions.size()];
        for (int i = 0; i < regions.size(); i++) {
            OcrRegion ruby = regions.get(i);
            if (ruby.lines.size() != 1) continue;
            int rw = ruby.width(), rh = ruby.height();
            if (rw <= 0 || rh <= 0) continue;
            for (int j = 0; j < regions.size(); j++) {
                if (i == j || drop[j]) continue;
                OcrRegion main = regions.get(j);
                if (!isStrip(main)) continue;
                int mw = medianLineWidth(main);
                if (rw > mw * .52f || rh > main.height() * .85f) continue;
                int gap = Math.max(ruby.left() - main.right(), main.left() - ruby.right());
                if (gap < -rw || gap > Math.max(6, Math.round(mw * .45f))) continue;
                int vOverlap = Math.min(ruby.bottom(), main.bottom()) - Math.max(ruby.top(), main.top());
                if (vOverlap * 100L >= rh * 60L) {
                    drop[i] = true;
                    break;
                }
            }
        }
        for (int i = regions.size() - 1; i >= 0; i--) {
            if (drop[i]) regions.remove(i);
        }
    }

    static boolean isColumnPage(List<OcrLine> lines) {
        int vertical = 0;
        for (OcrLine line : lines) if (line.height() > line.width()) vertical++;
        return vertical * 2 > lines.size();
    }

    static final Comparator<OcrLine> COLUMN_ORDER = (a, b) -> {
        int hOverlap = Math.min(a.right(), b.right()) - Math.max(a.left(), b.left());
        int vOverlap = Math.min(a.bottom(), b.bottom()) - Math.max(a.top(), b.top());
        boolean sameColumn = hOverlap * 10 >= Math.min(a.width(), b.width()) * 4
                && vOverlap * 10 < Math.min(a.height(), b.height()) * 3;
        if (!sameColumn) return Integer.compare(b.left() + b.right(), a.left() + a.right());
        return Integer.compare(a.top(), b.top());
    };

    static final Comparator<OcrLine> ROW_ORDER = (a, b) -> {
        if (a.top() != b.top()) return Integer.compare(a.top(), b.top());
        return Integer.compare(a.left(), b.left());
    };

    static List<OcrRegion> groupParagraphs(List<OcrLine> lines, Pixels pixels, int width, int height) {
        return groupParagraphs(lines, pixels, width, height, isColumnPage(lines), null, new Scratch());
    }

    static List<OcrRegion> groupParagraphs(List<OcrLine> lines, Pixels pixels, int width, int height,
                                           boolean columnPage) {
        return groupParagraphs(lines, pixels, width, height, columnPage, null, new Scratch());
    }

    private static List<OcrRegion> groupParagraphs(List<OcrLine> lines, Pixels pixels, int width, int height,
                                                   boolean columnPage, Map<OcrLine, LineAppearance> appCache,
                                                   Scratch scratch) {
        boolean allUnread = true;
        for (OcrLine line : lines) {
            if (!isUnreadText(line.text)) { allUnread = false; break; }
        }
        List<LineAppearance> appearances = new ArrayList<>(lines.size());
        for (OcrLine line : lines) {
            LineAppearance cached = appCache == null ? null : appCache.get(line);
            appearances.add(cached != null ? cached : measureLineAppearance(pixels, width, height, line.rect, scratch));
        }
        List<OcrRegion> regions = new ArrayList<>();
        List<LineAppearance> regionApps = new ArrayList<>();
        List<String> regionLastText = new ArrayList<>();
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            OcrLine line = lines.get(lineIndex);
            LineAppearance lineApp = appearances.get(lineIndex);
            boolean lineUnread = isUnreadText(line.text);
            int bestIndex = -1;
            int bestGap = Integer.MAX_VALUE;
            boolean opensPassage = startsPassage(line.text);
            boolean lineStartsList = startsListMarker(line.text);
            for (int rIdx = 0; rIdx < regions.size(); rIdx++) {
                if (opensPassage) continue;
                OcrRegion region = regions.get(rIdx);
                boolean regionUnread = isUnreadText(region.text);
                if (lineUnread != regionUnread || (!allUnread && lineUnread)) continue;
                int[] last = region.lines.get(region.lines.size() - 1);
                int gap = line.top() - last[3];
                float h = Math.max(1f, region.lineHeight);
                int overlap = Math.min(last[2], line.right()) - Math.max(last[0], line.left());
                boolean sentenceEnded = endsSentence(region.text);
                boolean verticalStrip = (last[3] - last[1]) * 5 > (last[2] - last[0]) * 6
                        && line.height() * 5 > line.width() * 6;
                float maxGap;
                if (verticalStrip) {
                    float charSize = Math.max(1f, Math.min(last[2] - last[0], line.width()));
                    maxGap = charSize * .75f;
                } else if (columnPage) {
                    maxGap = h * .9f;
                } else {
                    boolean alignedLeft = Math.abs(line.left() - last[0]) <= Math.max(10f, h * 1.15f);
                    maxGap = (!sentenceEnded && alignedLeft) ? h * .92f : h * .55f;
                }
                float minRatio = columnPage ? .65f : (sentenceEnded ? .80f : .55f);
                float maxRatio = columnPage ? 1.45f : 1.24f;
                if (gap < -h * .25f || gap > maxGap || gap >= bestGap
                        || line.height() < h * minRatio || line.height() > h * maxRatio) continue;
                int centerLast = (last[0] + last[2]) / 2;
                int centerLine = (line.left() + line.right()) / 2;
                boolean centerAligned = Math.abs(centerLast - centerLine) <= Math.max(6, Math.round(h * .75f));
                boolean alignedHorizontally = Math.abs(line.left() - last[0]) <= h * 2
                        || Math.abs(line.right() - last[2]) <= h || centerAligned;
                if (!alignedHorizontally
                        || overlap < (centerAligned ? .50f : .65f) * Math.min(last[2] - last[0], line.width()))
                    continue;
                if (!columnPage) {
                    if (lineStartsList) continue;
                    if (!appearanceMatchesVertical(regionApps.get(rIdx), lineApp, pixels, width, height, last, line.rect, scratch))
                        continue;
                    boolean rtlRegion = hasRtlScript(region.text) || hasRtlScript(line.text);
                    if (!centerAligned && (rtlRegion
                            ? (last[2] - line.right() > h * 1.1f
                                || (region.lines.size() >= 2 && line.right() - last[2] > h * 1.1f))
                            : (line.left() - last[0] > h * 1.1f
                                || (region.lines.size() >= 2 && last[0] - line.left() > h * 1.1f))))
                        continue;
                    int lastW = last[2] - last[0];
                    boolean tightLeftAligned = Math.abs(line.left() - last[0]) <= Math.max(8f, h * .65f)
                            && gap <= h * .55f;
                    if (line.width() > h * 4 && lastW < line.width() * .72f
                            && (!centerAligned || sentenceEnded || gap > h * .45f)
                            && !(tightLeftAligned && !sentenceEnded && lastW >= h * 4f))
                        continue;
                    if (region.lines.size() >= 2 && !centerAligned
                            && (rtlRegion ? (last[0] > region.left() + (int) (h * 1.2f))
                                          : (last[2] < region.right() - (int) (h * 1.2f)))
                            && !(tightLeftAligned && !sentenceEnded && lastW >= region.width() * .55f))
                        continue;
                    if (sentenceEnded
                            && (lineStartsList || gap > h * .38f || line.height() < h * .86f
                                || lastW < Math.max(region.width(), line.width()) * .88f))
                        continue;
                    if (lastW < h * 5.5f && line.width() < h * 5.5f && gap > h * .32f)
                        continue;
                    if (region.lines.size() >= 2) {
                        int[] intraGaps = new int[region.lines.size() - 1];
                        for (int k = 1; k < region.lines.size(); k++) {
                            intraGaps[k - 1] = Math.max(0, region.lines.get(k)[1] - region.lines.get(k - 1)[3]);
                        }
                        Arrays.sort(intraGaps);
                        int medianIntra = intraGaps[intraGaps.length / 2];
                        if (gap > Math.max(h * .45f, medianIntra * 1.45f + 2f)) continue;
                    }
                    if (startsListMarker(regionLastText.get(rIdx)) && sentenceEnded) continue;
                }
                if (region.text.length() + line.text.length() + 1 > 8192
                        || hasSeparator(pixels, width, height, last, line.rect)) continue;
                int[] joined = OcrRegion.union(region.rect, line.rect);
                if (crossesOtherLine(joined, line, region, lines)) continue;
                bestIndex = rIdx;
                bestGap = gap;
            }
            if (bestIndex < 0) {
                regions.add(new OcrRegion(line.rect, line.text, line.rect, line.height(), line.confidence));
                regionApps.add(lineApp);
                regionLastText.add(line.text);
                continue;
            }
            OcrRegion best = regions.get(bestIndex);
            if (lineApp.hasInk) regionApps.set(bestIndex, lineApp);
            regionLastText.set(bestIndex, line.text);
            best.confidence = Math.min(best.confidence, line.confidence);
            best.text = best.text + "\n" + line.text;
            best.lines.add(line.rect.clone());
            best.rect = OcrRegion.union(best.rect, line.rect);
            best.lineHeight = medianHeight(best.lines);
        }
        return regions;
    }

    private static void joinStrips(List<OcrRegion> regions, Pixels pixels, int width, int height, Scratch scratch) {
        int n = regions.size();
        if (n < 2) {
            for (OcrRegion region : regions) if (isStrip(region)) region.lineHeight = medianLineWidth(region);
            return;
        }
        boolean[] strip = new boolean[n];
        int[] colWidth = new int[n];
        int[] parent = new int[n];
        LineAppearance[] apps = new LineAppearance[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            strip[i] = isStrip(regions.get(i));
            if (strip[i]) colWidth[i] = medianLineWidth(regions.get(i));
            apps[i] = measureLineAppearance(pixels, width, height, regions.get(i).rect, scratch);
        }
        for (int i = 0; i < n; i++) {
            if (!strip[i]) continue;
            for (int j = i + 1; j < n; j++) {
                boolean tailJ = strip[j] || isColumnTail(regions.get(j), colWidth[i]);
                if (!tailJ) continue;
                int wJ = strip[j] ? colWidth[j] : regions.get(j).width();
                if (hasInterveningStrip(regions, i, j)) continue;
                if (canJoinStrips(regions.get(i), colWidth[i], regions.get(j), wJ,
                        apps[i], apps[j], pixels, width, height, scratch)) {
                    int rootA = findRoot(parent, i), rootB = findRoot(parent, j);
                    if (rootA != rootB) parent[Math.max(rootA, rootB)] = Math.min(rootA, rootB);
                }
            }
        }
        List<List<OcrRegion>> grouped = new ArrayList<>();
        int[] groupIndex = new int[n];
        Arrays.fill(groupIndex, -1);
        for (int i = 0; i < n; i++) {
            int root = findRoot(parent, i);
            if (groupIndex[root] < 0) {
                groupIndex[root] = grouped.size();
                grouped.add(new ArrayList<>());
            }
            grouped.get(groupIndex[root]).add(regions.get(i));
        }
        List<OcrRegion> merged = new ArrayList<>(grouped.size());
        for (List<OcrRegion> group : grouped) {
            if (group.size() == 1) {
                OcrRegion single = group.get(0);
                if (isStrip(single)) single.lineHeight = medianLineWidth(single);
                merged.add(single);
                continue;
            }
            group.sort((a, b) -> {
                int r = Integer.compare(b.right(), a.right());
                return r != 0 ? r : Integer.compare(a.top(), b.top());
            });
            OcrRegion first = group.get(0);
            for (int k = 1; k < group.size(); k++) first.join(group.get(k), " ");
            first.lineHeight = medianLineWidth(first);
            merged.add(first);
        }
        regions.clear();
        regions.addAll(merged);
    }

    private static boolean isColumnTail(OcrRegion region, float stripW) {
        if (isStrip(region)) return true;
        if (region.lines.size() != 1) return false;
        int[] line = region.lines.get(0);
        int w = line[2] - line[0], h = line[3] - line[1];
        return w >= stripW * .55f && w <= stripW * 1.45f && h * 2 >= w && h <= stripW * 2.5f;
    }

    private static boolean hasInterveningStrip(List<OcrRegion> regions, int i, int j) {
        OcrRegion a = regions.get(i), b = regions.get(j);
        OcrRegion right = (a.left() + a.right()) >= (b.left() + b.right()) ? a : b;
        OcrRegion left = right == a ? b : a;
        if (right.left() <= left.right()) return false;
        int minT = Math.min(left.top(), right.top());
        int maxB = Math.max(left.bottom(), right.bottom());
        for (int k = 0; k < regions.size(); k++) {
            if (k == i || k == j) continue;
            OcrRegion mid = regions.get(k);
            int cx = (mid.left() + mid.right()) / 2;
            if (cx <= left.right() || cx >= right.left()) continue;
            int vOv = Math.min(mid.bottom(), maxB) - Math.max(mid.top(), minT);
            if (vOv * 100L >= mid.height() * 35L) return true;
        }
        return false;
    }

    private static boolean canJoinStrips(OcrRegion a, int widthA, OcrRegion b, int widthB,
                                         LineAppearance appA, LineAppearance appB,
                                         Pixels pixels, int width, int height, Scratch scratch) {
        int centerXA = (a.left() + a.right()) / 2, centerXB = (b.left() + b.right()) / 2;
        OcrRegion right = centerXA >= centerXB ? a : b;
        OcrRegion left = right == a ? b : a;
        int minCol = Math.max(1, Math.min(widthA, widthB));
        int maxCol = Math.max(widthA, widthB);
        if (maxCol > minCol * 2.4f) return false;
        int spacing = right.left() - left.right();
        if (spacing < -minCol * .5f || spacing > minCol * 1.45f) return false;
        int overlap = Math.min(right.bottom(), left.bottom()) - Math.max(right.top(), left.top());
        int minH = Math.min(right.height(), left.height());
        if (overlap <= 0 || overlap * 100L <= minH * 45L) return false;
        float centerYA = (right.top() + right.bottom()) / 2f;
        float centerYB = (left.top() + left.bottom()) / 2f;
        if (Math.abs(centerYA - centerYB) > Math.max(right.height(), left.height()) * .55f) return false;
        boolean tightGap = spacing <= minCol * .55f;
        if (tightGap) {
            if (appA.hasInk && appB.hasInk) {
                int bgDiff = Math.abs(appA.bgR - appB.bgR) + Math.abs(appA.bgG - appB.bgG) + Math.abs(appA.bgB - appB.bgB);
                int inkDiff = Math.abs(appA.inkR - appB.inkR) + Math.abs(appA.inkG - appB.inkG) + Math.abs(appA.inkB - appB.inkB);
                if (bgDiff > 90 || inkDiff > 110) return false;
            }
        } else if (!appearanceMatches(appA, appB)) {
            return false;
        }
        return !hasVerticalStripBarrier(pixels, width, height, right.rect, left.rect, scratch);
    }

    private static int findRoot(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static int medianLineWidth(OcrRegion region) {
        int[] widths = new int[region.lines.size()];
        for (int i = 0; i < widths.length; i++) widths[i] = region.lines.get(i)[2] - region.lines.get(i)[0];
        Arrays.sort(widths);
        return Math.max(1, widths[widths.length / 2]);
    }

    private static void markVerticalRegions(List<OcrRegion> regions, boolean columnPage) {
        for (OcrRegion region : regions) {
            if (isStrip(region)) {
                region.vertical = true;
            } else if (columnPage && hasCjk(region.text)
                    && !(region.lines.size() == 1 && region.width() > region.height() * 1.65f)) {
                region.vertical = true;
            } else {
                region.vertical = false;
            }
        }
    }

    private static boolean hasCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA) return true;
        }
        return false;
    }

    private static boolean hasVerticalStripBarrier(Pixels pixels, int width, int height,
                                                   int[] rightBox, int[] leftBox, Scratch scratch) {
        if (pixels == null || width <= 0 || height <= 0) return false;
        int y0 = Math.max(0, Math.max(leftBox[1], rightBox[1]));
        int y1 = Math.min(height, Math.min(leftBox[3], rightBox[3]));
        int overlapH = y1 - y0;
        if (overlapH < 6) return false;

        int[] bgRight = sampleBackground(pixels, rightBox, width, height, scratch);
        int[] bgLeft = sampleBackground(pixels, leftBox, width, height, scratch);
        if (Math.abs(bgRight[0] - bgLeft[0]) + Math.abs(bgRight[1] - bgLeft[1])
                + Math.abs(bgRight[2] - bgLeft[2]) > 150) {
            return true;
        }
        int gap = rightBox[0] - leftBox[2];
        if (gap <= 3) return false;
        int x0 = Math.max(0, leftBox[2] + 1);
        int x1 = Math.min(width, rightBox[0] - 1);
        if (x1 <= x0) return false;

        int bgR = (bgRight[0] + bgLeft[0]) / 2;
        int bgG = (bgRight[1] + bgLeft[1]) / 2;
        int bgB = (bgRight[2] + bgLeft[2]) / 2;

        int span = x1 - x0;
        int[] prevRun = new int[span];
        int[] currRun = new int[span];
        int[] colHits = new int[span];
        int maxRun = 0;
        int rowsWithBarrier = 0;
        for (int y = y0; y < y1; y++) {
            boolean rowHit = false;
            for (int c = 0; c < span; c++) {
                int color = pixels.at(x0 + c, y);
                int delta = Math.abs(((color >> 16) & 255) - bgR)
                        + Math.abs(((color >> 8) & 255) - bgG)
                        + Math.abs((color & 255) - bgB);
                if (delta > 110) {
                    rowHit = true;
                    colHits[c]++;
                    int bestPrev = 0;
                    for (int dc = -4; dc <= 4; dc++) {
                        int pc = c + dc;
                        if (pc >= 0 && pc < span) bestPrev = Math.max(bestPrev, prevRun[pc]);
                    }
                    currRun[c] = bestPrev + 1;
                    if (currRun[c] > maxRun) maxRun = currRun[c];
                } else {
                    currRun[c] = 0;
                }
            }
            if (rowHit) rowsWithBarrier++;
            int[] swap = prevRun;
            prevRun = currRun;
            currRun = swap;
        }
        if (maxRun >= Math.max(14, Math.round(overlapH * .50f))) return true;
        if (rowsWithBarrier >= overlapH * .75f && maxRun >= Math.max(12, Math.round(overlapH * .35f))) return true;

        int extPad = Math.max(8, Math.min(24, overlapH / 4));
        int extY0 = Math.max(0, y0 - extPad);
        int extY1 = Math.min(height, y1 + extPad);
        int topLen = y0 - extY0;
        int botLen = extY1 - y1;
        if (topLen >= 4 && botLen >= 4 && rowsWithBarrier >= overlapH * .55f) {
            for (int c = 0; c < span; c++) {
                int inRange = colHits[c];
                if (c > 0) inRange = Math.max(inRange, colHits[c - 1]);
                if (c + 1 < span) inRange = Math.max(inRange, colHits[c + 1]);
                if (inRange < overlapH * .50f) continue;
                int topHits = 0, botHits = 0;
                for (int y = extY0; y < y0; y++) if (columnHasBarrier(pixels, x0, span, c, y, bgR, bgG, bgB)) topHits++;
                for (int y = y1; y < extY1; y++) if (columnHasBarrier(pixels, x0, span, c, y, bgR, bgG, bgB)) botHits++;
                if (topHits >= topLen * .60f && botHits >= botLen * .60f) return true;
            }
        }
        int minCol = Math.max(1, Math.min(leftBox[2] - leftBox[0], rightBox[2] - rightBox[0]));
        if (gap > minCol * .65f && span >= 12) {
            int notchDepth = Math.max(18, Math.min(80, overlapH / 2));
            int topScan0 = Math.max(0, y0 - notchDepth);
            int botScan1 = Math.min(height, y1 + notchDepth);
            int cx0 = x0 + span / 5;
            int cx1 = Math.max(cx0 + 1, x1 - span / 5);
            int topNotchRows = 0, botNotchRows = 0;
            for (int y = topScan0; y < Math.min(height, y0 + Math.min(36, overlapH / 4)); y++) {
                if (rowHasDarkNotch(pixels, cx0, cx1, y, bgR, bgG, bgB)) topNotchRows++;
            }
            for (int y = Math.max(0, y1 - Math.min(36, overlapH / 4)); y < botScan1; y++) {
                if (rowHasDarkNotch(pixels, cx0, cx1, y, bgR, bgG, bgB)) botNotchRows++;
            }
            if ((topNotchRows >= 6 && botNotchRows >= 6) || topNotchRows >= 18 || botNotchRows >= 18) {
                return true;
            }
        }
        return false;
    }

    private static boolean rowHasDarkNotch(Pixels pixels, int x0, int x1, int y, int bgR, int bgG, int bgB) {
        int dark = 0;
        for (int x = x0; x < x1; x++) {
            int color = pixels.at(x, y);
            int delta = Math.abs(((color >> 16) & 255) - bgR)
                    + Math.abs(((color >> 8) & 255) - bgG)
                    + Math.abs((color & 255) - bgB);
            if (delta > 120) {
                if (++dark >= 2) return true;
            }
        }
        return false;
    }

    private static boolean hasVerticalDivider(Pixels pixels, int width, int height, int[] leftRect, int[] rightRect) {
        if (pixels == null || width <= 2 || height <= 2) return false;
        if (rightRect[0] - leftRect[2] < 3) return false;
        int top = Math.max(0, Math.max(leftRect[1], rightRect[1]) - 2);
        int bottom = Math.min(height, Math.min(leftRect[3], rightRect[3]) + 2);
        int span = bottom - top;
        if (span < 8) return false;
        int startX = Math.max(1, leftRect[2] + 1);
        int endX = Math.min(width - 2, rightRect[0] - 1);
        if (endX < startX) return false;
        for (int x = startX; x <= endX; x++) {
            int edges = 0;
            int minR = 255, maxR = 0, minG = 255, maxG = 0, minB = 255, maxB = 0;
            for (int y = top; y < bottom; y++) {
                int c = pixels.at(x, y);
                int cl = pixels.at(x - 1, y);
                int cr = pixels.at(x + 1, y);
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int deltaL = Math.abs(r - ((cl >> 16) & 255)) + Math.abs(g - ((cl >> 8) & 255)) + Math.abs(b - (cl & 255));
                int deltaR = Math.abs(r - ((cr >> 16) & 255)) + Math.abs(g - ((cr >> 8) & 255)) + Math.abs(b - (cr & 255));
                if (Math.max(deltaL, deltaR) > 16) edges++;
                if (r < minR) minR = r; if (r > maxR) maxR = r;
                if (g < minG) minG = g; if (g > maxG) maxG = g;
                if (b < minB) minB = b; if (b > maxB) maxB = b;
            }
            boolean verticalEdge = edges > span * .65;
            boolean uniformStroke = (maxR - minR) + (maxG - minG) + (maxB - minB) <= 36 && edges > span * .45;
            if (verticalEdge || uniformStroke) return true;
        }
        return false;
    }

    private static boolean columnHasBarrier(Pixels pixels, int x0, int span, int c, int y, int bgR, int bgG, int bgB) {
        int cStart = Math.max(0, c - 1), cEnd = Math.min(span - 1, c + 1);
        for (int cc = cStart; cc <= cEnd; cc++) {
            int color = pixels.at(x0 + cc, y);
            int delta = Math.abs(((color >> 16) & 255) - bgR)
                    + Math.abs(((color >> 8) & 255) - bgG)
                    + Math.abs((color & 255) - bgB);
            if (delta > 110) return true;
        }
        return false;
    }

    private static int[] sampleBackground(Pixels pixels, int[] box, int width, int height, Scratch scratch) {
        int x0 = Math.max(0, box[0]), y0 = Math.max(0, box[1]);
        int x1 = Math.min(width, box[2]), y1 = Math.min(height, box[3]);
        if (x1 <= x0 || y1 <= y0) return new int[]{255, 255, 255};
        int[] counts = scratch.bgCounts;
        int[] touched = scratch.bgTouched;
        int[] sumR = scratch.bgSumR, sumG = scratch.bgSumG, sumB = scratch.bgSumB;
        int stepX = Math.max(1, (x1 - x0) / 16), stepY = Math.max(1, (y1 - y0) / 16);
        int touchedCount = 0;
        for (int y = y0; y < y1; y += stepY) {
            for (int x = x0; x < x1; x += stepX) {
                int c = pixels.at(x, y);
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int key = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
                if (counts[key] == 0) touched[touchedCount++] = key;
                counts[key]++;
                sumR[key] += r; sumG[key] += g; sumB[key] += b;
            }
        }
        int winner = 0;
        int winCount = -1;
        int wr = 255, wg = 255, wb = 255;
        for (int i = 0; i < touchedCount; i++) {
            int k = touched[i];
            int cnt = counts[k];
            if (cnt > winCount || (cnt == winCount && k < winner)) {
                winCount = cnt;
                winner = k;
                wr = sumR[k] / cnt;
                wg = sumG[k] / cnt;
                wb = sumB[k] / cnt;
            }
            counts[k] = 0;
            sumR[k] = 0;
            sumG[k] = 0;
            sumB[k] = 0;
        }
        return new int[]{wr, wg, wb};
    }

    static LineAppearance measureLineAppearance(Pixels pixels, int width, int height, int[] rect) {
        return measureLineAppearance(pixels, width, height, rect, new Scratch());
    }

    static LineAppearance measureLineAppearance(Pixels pixels, int width, int height, int[] rect, Scratch scratch) {
        LineAppearance result = new LineAppearance();
        if (pixels == null || !OcrRegion.valid(rect)) return result;
        int x0 = Math.max(0, rect[0]), y0 = Math.max(0, rect[1]);
        int x1 = Math.min(width, rect[2]), y1 = Math.min(height, rect[3]);
        int bw = x1 - x0, bh = y1 - y0;
        if (bw <= 0 || bh <= 0) return result;
        int tileW = bw > 140 ? 96 : bw;
        int numTiles = Math.max(1, (bw + tileW - 1) / tileW);
        int stepX = Math.max(1, bw / 160);
        int[] bins = scratch.bins;
        int[] touched = scratch.touched;
        long bgSumR = 0, bgSumG = 0, bgSumB = 0, bgCount = 0;
        long totalSampled = 0;
        int[] tileBgR = new int[numTiles], tileBgG = new int[numTiles], tileBgB = new int[numTiles];
        for (int t = 0; t < numTiles; t++) {
            int tx0 = x0 + t * tileW;
            int tx1 = Math.min(x1, tx0 + tileW);
            int touchedCount = 0;
            int sampled = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = tx0; x < tx1; x += stepX) {
                    int k = bin12(pixels.at(x, y));
                    if (bins[k] == 0) touched[touchedCount++] = k;
                    bins[k]++;
                    sampled++;
                }
            }
            if (sampled == 0) continue;
            totalSampled += sampled;
            int mode = 0, modeCount = -1;
            for (int i = 0; i < touchedCount; i++) {
                int k = touched[i];
                int cnt = bins[k];
                if (cnt > modeCount || (cnt == modeCount && k < mode)) {
                    modeCount = cnt;
                    mode = k;
                }
            }
            if (modeCount < sampled * .45) {
                int rx0 = Math.max(0, tx0 - 2), ry0 = Math.max(0, y0 - 2);
                int rx1 = Math.min(width, tx1 + 2), ry1 = Math.min(height, y1 + 2);
                for (int y = ry0; y < ry1; y++) {
                    for (int x = rx0; x < rx1; x += stepX) {
                        if (x >= tx0 && x < tx1 && y >= y0 && y < y1) continue;
                        int k = bin12(pixels.at(x, y));
                        if (bins[k] == 0) touched[touchedCount++] = k;
                        bins[k] += 2;
                    }
                }
                mode = 0;
                modeCount = -1;
                for (int i = 0; i < touchedCount; i++) {
                    int k = touched[i];
                    int cnt = bins[k];
                    if (cnt > modeCount || (cnt == modeCount && k < mode)) {
                        modeCount = cnt;
                        mode = k;
                    }
                }
            }
            for (int i = 0; i < touchedCount; i++) bins[touched[i]] = 0;

            int br = ((mode >> 8) & 15) * 16 + 8;
            int bg = ((mode >> 4) & 15) * 16 + 8;
            int bb = (mode & 15) * 16 + 8;
            long tBgR = 0, tBgG = 0, tBgB = 0, tBgCnt = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = tx0; x < tx1; x += stepX) {
                    int c = pixels.at(x, y);
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    int dist = Math.abs(r - br) + Math.abs(g - bg) + Math.abs(b - bb);
                    if (dist < 48) {
                        tBgR += r; tBgG += g; tBgB += b; tBgCnt++;
                    }
                }
            }
            if (tBgCnt > 0) {
                tileBgR[t] = (int) (tBgR / tBgCnt);
                tileBgG[t] = (int) (tBgG / tBgCnt);
                tileBgB[t] = (int) (tBgB / tBgCnt);
                bgSumR += tBgR; bgSumG += tBgG; bgSumB += tBgB; bgCount += tBgCnt;
            } else {
                tileBgR[t] = br; tileBgG[t] = bg; tileBgB[t] = bb;
            }
        }
        if (totalSampled == 0 || bgCount < totalSampled * .22) return result;
        int avgBgR = (int) (bgSumR / bgCount);
        int avgBgG = (int) (bgSumG / bgCount);
        int avgBgB = (int) (bgSumB / bgCount);

        int[] fgCount = scratch.fgCount;
        int[] fgTouched = scratch.fgTouched;
        int[] fgR = scratch.fgR, fgG = scratch.fgG, fgB = scratch.fgB;
        int fgTouchedCount = 0;
        long inkTotal = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x += stepX) {
                int t = Math.min(numTiles - 1, (x - x0) / tileW);
                int c = pixels.at(x, y);
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int dist = Math.abs(r - tileBgR[t]) + Math.abs(g - tileBgG[t]) + Math.abs(b - tileBgB[t]);
                if (dist >= 54) {
                    int k = bin12(c);
                    if (fgCount[k] == 0) fgTouched[fgTouchedCount++] = k;
                    fgCount[k]++;
                    fgR[k] += r; fgG[k] += g; fgB[k] += b;
                    inkTotal++;
                }
            }
        }
        int selected = -1;
        int peakR = 0, peakG = 0, peakB = 0;
        if (inkTotal >= 4 && inkTotal <= totalSampled * .88) {
            double maxDist = 0;
            for (int i = 0; i < fgTouchedCount; i++) {
                int k = fgTouched[i];
                int cnt = fgCount[k];
                if (cnt < 2) continue;
                double d = Math.abs(fgR[k] / (double) cnt - avgBgR)
                        + Math.abs(fgG[k] / (double) cnt - avgBgG)
                        + Math.abs(fgB[k] / (double) cnt - avgBgB);
                if (d > maxDist) maxDist = d;
            }
            double bestWeight = 0;
            for (int i = 0; i < fgTouchedCount; i++) {
                int k = fgTouched[i];
                int cnt = fgCount[k];
                if (cnt < 2) continue;
                double d = Math.abs(fgR[k] / (double) cnt - avgBgR)
                        + Math.abs(fgG[k] / (double) cnt - avgBgG)
                        + Math.abs(fgB[k] / (double) cnt - avgBgB);
                if (d < maxDist * .55) continue;
                double w = cnt * d * d;
                if (w > bestWeight || (w == bestWeight && (selected < 0 || k < selected))) {
                    bestWeight = w;
                    selected = k;
                }
            }
            if (selected >= 0) {
                int cnt = fgCount[selected];
                peakR = fgR[selected] / cnt;
                peakG = fgG[selected] / cnt;
                peakB = fgB[selected] / cnt;
            }
        }
        for (int i = 0; i < fgTouchedCount; i++) {
            int k = fgTouched[i];
            fgCount[k] = 0;
            fgR[k] = 0;
            fgG[k] = 0;
            fgB[k] = 0;
        }
        if (selected < 0) return result;
        result.hasInk = true;
        result.bgR = avgBgR; result.bgG = avgBgG; result.bgB = avgBgB;
        result.inkR = peakR; result.inkG = peakG; result.inkB = peakB;
        return result;
    }

    static boolean appearanceMatches(LineAppearance a, LineAppearance b) {
        if (!a.hasInk || !b.hasInk) return true;
        int bgDiff = Math.abs(a.bgR - b.bgR) + Math.abs(a.bgG - b.bgG) + Math.abs(a.bgB - b.bgB);
        if (bgDiff > 42) return false;
        return inkMatches(a, b);
    }

    private static boolean inkMatches(LineAppearance a, LineAppearance b) {
        int inkDiff = Math.abs(a.inkR - b.inkR) + Math.abs(a.inkG - b.inkG) + Math.abs(a.inkB - b.inkB);
        if (inkDiff > 72) return false;
        int chromaA = a.inkChroma(), chromaB = b.inkChroma();
        if ((chromaA >= 42 && chromaB <= 22) || (chromaB >= 42 && chromaA <= 22)) return false;
        return true;
    }

    private static boolean appearanceMatchesVertical(LineAppearance a, LineAppearance b, Pixels pixels,
                                                     int width, int height, int[] rectA, int[] rectB,
                                                     Scratch scratch) {
        if (!a.hasInk || !b.hasInk) return true;
        if (!inkMatches(a, b)) return false;
        int bgDiff = Math.abs(a.bgR - b.bgR) + Math.abs(a.bgG - b.bgG) + Math.abs(a.bgB - b.bgB);
        if (bgDiff <= 42) return true;
        if (pixels == null) return false;
        int ovL = Math.max(rectA[0], rectB[0]);
        int ovR = Math.min(rectA[2], rectB[2]);
        if (ovR - ovL < 16) return false;
        int[] subA = sampleBackground(pixels, new int[]{ovL, rectA[1], ovR, rectA[3]}, width, height, scratch);
        int[] subB = sampleBackground(pixels, new int[]{ovL, rectB[1], ovR, rectB[3]}, width, height, scratch);
        int localBgDiff = Math.abs(subA[0] - subB[0]) + Math.abs(subA[1] - subB[1]) + Math.abs(subA[2] - subB[2]);
        return localBgDiff <= 48;
    }

    private static int[] horizontalInkSpan(Pixels pixels, int[] rect, LineAppearance app) {
        if (pixels == null || !OcrRegion.valid(rect) || !app.hasInk) return new int[]{rect[0], rect[2]};
        int minX = rect[2], maxX = rect[0];
        for (int y = rect[1]; y < rect[3]; y++) {
            for (int x = rect[0]; x < rect[2]; x++) {
                int c = pixels.at(x, y);
                int dist = Math.abs(((c >> 16) & 255) - app.bgR)
                        + Math.abs(((c >> 8) & 255) - app.bgG)
                        + Math.abs((c & 255) - app.bgB);
                if (dist >= 48) {
                    if (x < minX) minX = x;
                    if (x + 1 > maxX) maxX = x + 1;
                }
            }
        }
        if (minX >= maxX) return new int[]{rect[0], rect[2]};
        return new int[]{minX, maxX};
    }

    private static boolean isStrip(OcrRegion region) {
        if (region.lines.isEmpty()) return false;
        int tall = 0;
        for (int[] line : region.lines) {
            int w = line[2] - line[0], h = line[3] - line[1];
            if (w > 0 && h * 5 > w * 6) tall++;
        }
        return tall >= 1 && tall * 2 >= region.lines.size();
    }

    private static void removeRedundant(List<OcrLine> lines) {
        for (int i = 0; i < lines.size(); ) {
            boolean redundant = false;
            for (int j = 0; j < lines.size(); j++) {
                if (i == j || lines.get(j).confidence < .65f || lines.get(i).confidence >= .65f) continue;
                int[] a = lines.get(i).rect, b = lines.get(j).rect;
                int[] overlap = OcrRegion.intersect(a, b);
                boolean unread = isUnreadText(lines.get(i).text);
                if (OcrRegion.valid(overlap)
                        && (long) (overlap[2] - overlap[0]) * (overlap[3] - overlap[1])
                        >= (unread ? .45 : .65) * (long) (a[2] - a[0]) * (a[3] - a[1])
                        && (a[2] - a[0]) < (b[2] - b[0]) * .4f) {
                    redundant = true;
                    break;
                }
            }
            if (redundant) lines.remove(i);
            else i++;
        }
    }

    private static void joinFragments(List<OcrLine> lines, Pixels pixels, int width, int height,
                                      boolean allUnread, Map<OcrLine, LineAppearance> appCache, Scratch scratch) {
        for (int i = 0; i < lines.size(); i++) {
            for (int j = i + 1; j < lines.size(); ) {
                OcrLine lineI = lines.get(i), lineJ = lines.get(j);
                int[] a = lineI.rect, b = lineJ.rect;
                boolean unreadA = isUnreadText(lineI.text);
                boolean unreadB = isUnreadText(lineJ.text);
                if (!allUnread && (unreadA || unreadB)) { j++; continue; }
                if ((a[3] - a[1]) > (a[2] - a[0]) * 3 / 2 || (b[3] - b[1]) > (b[2] - b[0]) * 3 / 2) { j++; continue; }
                int hA = a[3] - a[1], hB = b[3] - b[1];
                int lineHeight = Math.min(hA, hB);
                if (Math.max(hA, hB) > Math.round(lineHeight * 1.32f)) { j++; continue; }
                int centreA = (a[1] + a[3]) / 2, centreB = (b[1] + b[3]) / 2;
                if (Math.abs(centreA - centreB) > Math.max(3, lineHeight / 3)) { j++; continue; }
                int[] overlap = OcrRegion.intersect(a, b);
                boolean geomTouching = OcrRegion.valid(overlap) && (overlap[3] - overlap[1]) >= .75f * lineHeight
                        && (overlap[2] - overlap[0]) < .5f * Math.min(a[2] - a[0], b[2] - b[0]);
                int gap = Math.max(a[0], b[0]) - Math.min(a[2], b[2]);
                boolean geomAdjacent = gap <= Math.max(6, Math.round(lineHeight * .85f))
                        && gap >= -Math.max(4, lineHeight / 4);
                if (!geomTouching && !geomAdjacent) { j++; continue; }
                LineAppearance appA = appCache.get(lineI);
                if (appA == null) {
                    appA = measureLineAppearance(pixels, width, height, a, scratch);
                    appCache.put(lineI, appA);
                }
                LineAppearance appB = appCache.get(lineJ);
                if (appB == null) {
                    appB = measureLineAppearance(pixels, width, height, b, scratch);
                    appCache.put(lineJ, appB);
                }
                if (!appearanceMatches(appA, appB)) { j++; continue; }
                int[] leftRect = a[0] <= b[0] ? a : b;
                int[] rightRect = a[0] <= b[0] ? b : a;
                if (hasVerticalDivider(pixels, width, height, leftRect, rightRect)) { j++; continue; }
                int[] spanA = horizontalInkSpan(pixels, a, appA);
                int[] spanB = horizontalInkSpan(pixels, b, appB);
                int inkGap = Math.max(spanA[0], spanB[0]) - Math.min(spanA[1], spanB[1]);
                int maxInkGap = Math.max(10, Math.round(lineHeight * 1.45f));
                if (inkGap <= maxInkGap) {
                    boolean rtl = hasRtlScript(lineI.text) || hasRtlScript(lineJ.text);
                    lineI.text = (rtl ? a[0] > b[0] : a[0] < b[0])
                            ? lineI.text + " " + lineJ.text : lineJ.text + " " + lineI.text;
                    lineI.confidence = Math.min(lineI.confidence, lineJ.confidence);
                    lineI.rect = OcrRegion.union(a, b);
                    appCache.remove(lineI);
                    appCache.remove(lineJ);
                    lines.remove(j);
                } else j++;
            }
        }
    }

    private static boolean crossesOtherLine(int[] joined, OcrLine line, OcrRegion region, List<OcrLine> lines) {
        for (OcrLine other : lines) {
            if (other == line) continue;
            boolean member = false;
            for (int[] rect : region.lines) if (Arrays.equals(rect, other.rect)) { member = true; break; }
            if (member) continue;
            int[] intersection = OcrRegion.intersect(joined, other.rect);
            if (OcrRegion.valid(intersection)
                    && (intersection[3] - intersection[1]) > Math.min(other.height(), line.height()) * .25f) return true;
        }
        return false;
    }

    private static float medianHeight(List<int[]> lines) {
        int[] heights = new int[lines.size()];
        for (int i = 0; i < heights.length; i++) heights[i] = lines.get(i)[3] - lines.get(i)[1];
        Arrays.sort(heights);
        return heights[heights.length / 2];
    }

    static boolean startsPassage(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') continue;
            return PASSAGE_MARKERS.indexOf(c) >= 0;
        }
        return false;
    }

    static boolean startsListMarker(String text) {
        if (text == null) return false;
        int first = -1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t') { first = i; break; }
        }
        if (first < 0) return false;
        char ch = text.charAt(first);
        if (LIST_MARKERS.indexOf(ch) >= 0) return true;
        if (ch >= 0x2460 && ch <= 0x2473) return true;
        if ((ch == '(' || ch == '（') && first + 1 < text.length()) {
            char next = text.charAt(first + 1);
            if ((next >= '0' && next <= '9') || (next >= '０' && next <= '９')) return true;
        }
        return false;
    }

    static boolean endsSentence(String text) {
        if (text == null) return false;
        int end = text.length();
        while (end > 0) {
            char c = text.charAt(end - 1);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') end--;
            else break;
        }
        if (end == 0) return false;
        char c = text.charAt(end - 1);
        if (c == '.' || c == '!' || c == '?' || c == ':') return true;
        for (String closer : SENTENCE_CLOSERS) {
            int len = closer.length();
            if (end >= len && text.regionMatches(end - len, closer, 0, len)) return true;
        }
        return false;
    }

    private static boolean isUnreadText(String text) {
        return text == null || text.trim().isEmpty();
    }

    static boolean hasRtlScript(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x0590 && c <= 0x08FF) || (c >= 0xFB1D && c <= 0xFDFF) || (c >= 0xFE70 && c <= 0xFEFF))
                return true;
        }
        return false;
    }

    private static boolean hasSeparator(Pixels pixels, int width, int height, int[] a, int[] b) {
        if (pixels == null) return false;
        int left = Math.max(a[0], b[0]), right = Math.min(a[2], b[2]);
        int span = right - left;
        if (span < 20 || b[1] <= a[3]) return false;
        int startY = Math.max(1, a[3]);
        int endY = Math.min(height, b[1]);
        for (int y = startY; y < endY; y++) {
            int edges = 0, currentRun = 0, maxRun = 0, gap = 0;
            for (int x = left; x < right; x++) {
                int upper = pixels.at(x, y - 1), current = pixels.at(x, y);
                int delta = Math.abs(((current >> 16) & 255) - ((upper >> 16) & 255))
                        + Math.abs(((current >> 8) & 255) - ((upper >> 8) & 255))
                        + Math.abs((current & 255) - (upper & 255));
                if (delta > 28) {
                    edges++;
                    currentRun += 1 + gap;
                    gap = 0;
                    if (currentRun > maxRun) maxRun = currentRun;
                } else if (currentRun > 0 && gap < 1) {
                    gap++;
                } else {
                    currentRun = 0;
                    gap = 0;
                }
            }
            if ((edges > .60 * span && maxRun >= Math.max(16, (int) (span * .40))) || edges > .75 * span)
                return true;
        }
        return false;
    }

    private static int bin12(int color) {
        return (((color >> 20) & 15) << 8) | (((color >> 12) & 15) << 4) | ((color >> 4) & 15);
    }

    private static int[] clip(int[] rect, int width, int height) {
        int[] out = {Math.max(0, rect[0]), Math.max(0, rect[1]),
                Math.min(width, rect[2]), Math.min(height, rect[3])};
        return OcrRegion.valid(out) ? out : new int[]{0, 0, 0, 0};
    }

    static float coverage(String text, int width, int height) {
        if (width <= 0 || height <= 0) return 0f;
        double units = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x2E80 && c <= 0x9FFF) || (c >= 0xAC00 && c <= 0xD7AF)
                    || (c >= 0xF900 && c <= 0xFAFF) || (c >= 0xFF00 && c <= 0xFFEF))
                units += .95;
            else
                units += .55;
        }
        return (float) Math.min(1, units * height / (double) width);
    }
}
