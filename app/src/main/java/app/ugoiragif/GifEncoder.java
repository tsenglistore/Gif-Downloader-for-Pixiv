package app.ugoiragif;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * 簡單的動態 GIF 編碼器（不依賴 Android，可在一般 Java 上測試）。
 * 每一格用 Median Cut 產生自己的 256 色調色盤，再用 LZW 壓縮。
 */
public final class GifEncoder {

    private final OutputStream out;
    private final int width;
    private final int height;
    private boolean finished;

    // LZW 字典：key = prefix << 8 | pixel，用「世代編號」免去每次清空大陣列
    private final int[] dictCode = new int[1 << 20];
    private final int[] dictGen = new int[1 << 20];
    private int generation = 1;

    // Median Cut 用的直方圖（每個顏色通道取 5 bit，共 32768 格）
    private final int[] histCount = new int[32768];
    private final long[] histR = new long[32768];
    private final long[] histG = new long[32768];
    private final long[] histB = new long[32768];
    private final int[] bucketToIndex = new int[32768];

    public GifEncoder(OutputStream out, int width, int height) throws IOException {
        if (width < 1 || height < 1 || width > 65535 || height > 65535) {
            throw new IllegalArgumentException("圖片尺寸不合法: " + width + "x" + height);
        }
        this.out = out;
        this.width = width;
        this.height = height;
        writeHeader();
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    /** argb 長度必須是 width*height；delayMs 是這一格要停留的毫秒數 */
    public void addFrame(int[] argb, int delayMs) throws IOException {
        if (finished) throw new IllegalStateException("已經 finish 了");
        int n = width * height;
        if (argb.length < n) throw new IllegalArgumentException("像素數量不足");

        int[] palette = buildPalette(argb, n); // 同時填好 bucketToIndex
        int bits = 1;
        while ((1 << bits) < palette.length) bits++;
        int tableSize = 1 << bits;

        byte[] indexed = new byte[n];
        for (int i = 0; i < n; i++) {
            indexed[i] = (byte) bucketToIndex[bucketOf(argb[i])];
        }

        // Graphic Control Extension（延遲時間，單位 1/100 秒）
        int cs = Math.max(2, Math.round(delayMs / 10f));
        if (cs > 65535) cs = 65535;
        out.write(0x21); out.write(0xF9); out.write(4);
        out.write(0x04); // disposal = 不清除，無透明色
        writeShort(cs);
        out.write(0); out.write(0);

        // Image Descriptor + Local Color Table
        out.write(0x2C);
        writeShort(0); writeShort(0);
        writeShort(width); writeShort(height);
        out.write(0x80 | (bits - 1));
        for (int i = 0; i < tableSize; i++) {
            int c = i < palette.length ? palette[i] : 0;
            out.write((c >> 16) & 0xFF);
            out.write((c >> 8) & 0xFF);
            out.write(c & 0xFF);
        }

        writeLzw(indexed, Math.max(2, bits));
    }

    public void finish() throws IOException {
        if (finished) return;
        finished = true;
        out.write(0x3B);
        out.flush();
    }

    // ---------------------------------------------------------------- 檔頭

    private void writeHeader() throws IOException {
        out.write(new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        writeShort(width);
        writeShort(height);
        out.write(0x70); // 沒有全域色表
        out.write(0);
        out.write(0);
        // NETSCAPE2.0：無限循環播放
        out.write(0x21); out.write(0xFF); out.write(11);
        out.write(new byte[]{'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0'});
        out.write(3); out.write(1);
        writeShort(0);
        out.write(0);
    }

    private void writeShort(int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    // ---------------------------------------------------------------- 調色盤（Median Cut）

    private static int bucketOf(int c) {
        return ((c >> 19) & 0x1F) << 10 | ((c >> 11) & 0x1F) << 5 | ((c >> 3) & 0x1F);
    }

    private int[] buildPalette(int[] argb, int n) {
        Arrays.fill(histCount, 0);
        Arrays.fill(histR, 0);
        Arrays.fill(histG, 0);
        Arrays.fill(histB, 0);
        for (int i = 0; i < n; i++) {
            int c = argb[i];
            int b = bucketOf(c);
            histCount[b]++;
            histR[b] += (c >> 16) & 0xFF;
            histG[b] += (c >> 8) & 0xFF;
            histB[b] += c & 0xFF;
        }
        int used = 0;
        for (int b = 0; b < 32768; b++) if (histCount[b] > 0) used++;
        int[] ids = new int[used];
        int k = 0;
        for (int b = 0; b < 32768; b++) if (histCount[b] > 0) ids[k++] = b;

        // boxes: 每個 box 是 ids 裡的一段 [start, end)
        int maxBoxes = 256;
        int[] boxStart = new int[maxBoxes];
        int[] boxEnd = new int[maxBoxes];
        int boxCount = 1;
        boxStart[0] = 0;
        boxEnd[0] = used;

        int[] tmp = new int[used];
        while (boxCount < maxBoxes) {
            // 找「像素數 × 色彩範圍」最大、而且能切的 box
            int best = -1;
            long bestScore = 0;
            int bestAxis = 0;
            for (int i = 0; i < boxCount; i++) {
                int s = boxStart[i], e = boxEnd[i];
                if (e - s < 2) continue;
                int[] span = spans(ids, s, e);
                int axis = span[0] >= span[1] && span[0] >= span[2] ? 0 : (span[1] >= span[2] ? 1 : 2);
                long pixels = 0;
                for (int j = s; j < e; j++) pixels += histCount[ids[j]];
                long score = pixels * (span[axis] + 1);
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                    bestAxis = axis;
                }
            }
            if (best < 0) break;

            int s = boxStart[best], e = boxEnd[best];
            int shift = bestAxis == 0 ? 10 : (bestAxis == 1 ? 5 : 0);
            for (int j = s; j < e; j++) {
                int id = ids[j];
                tmp[j] = (((id >> shift) & 0x1F) << 15) | id;
            }
            Arrays.sort(tmp, s, e);
            long total = 0;
            for (int j = s; j < e; j++) {
                ids[j] = tmp[j] & 0x7FFF;
                total += histCount[ids[j]];
            }
            long acc = 0;
            int mid = s + 1;
            for (int j = s; j < e - 1; j++) {
                acc += histCount[ids[j]];
                if (acc * 2 >= total) { mid = j + 1; break; }
                mid = j + 2;
            }
            if (mid >= e) mid = e - 1;
            if (mid <= s) mid = s + 1;
            boxStart[boxCount] = mid;
            boxEnd[boxCount] = e;
            boxEnd[best] = mid;
            boxCount++;
        }

        int[] palette = new int[Math.max(2, boxCount)];
        for (int i = 0; i < boxCount; i++) {
            long cnt = 0, r = 0, g = 0, bl = 0;
            for (int j = boxStart[i]; j < boxEnd[i]; j++) {
                int id = ids[j];
                cnt += histCount[id];
                r += histR[id];
                g += histG[id];
                bl += histB[id];
                bucketToIndex[id] = i;
            }
            if (cnt == 0) cnt = 1;
            palette[i] = (int) (r / cnt) << 16 | (int) (g / cnt) << 8 | (int) (bl / cnt);
        }
        return palette;
    }

    private static int[] spans(int[] ids, int s, int e) {
        int rMin = 31, rMax = 0, gMin = 31, gMax = 0, bMin = 31, bMax = 0;
        for (int j = s; j < e; j++) {
            int id = ids[j];
            int r = (id >> 10) & 0x1F, g = (id >> 5) & 0x1F, b = id & 0x1F;
            if (r < rMin) rMin = r;
            if (r > rMax) rMax = r;
            if (g < gMin) gMin = g;
            if (g > gMax) gMax = g;
            if (b < bMin) bMin = b;
            if (b > bMax) bMax = b;
        }
        return new int[]{rMax - rMin, gMax - gMin, bMax - bMin};
    }

    // ---------------------------------------------------------------- LZW

    private int curBits;
    private int maxCode;
    private int nextCode;
    private int bitBuf;
    private int bitCount;
    private final byte[] block = new byte[255];
    private int blockLen;

    private void writeLzw(byte[] pixels, int minCodeSize) throws IOException {
        out.write(minCodeSize);
        int clear = 1 << minCodeSize;
        int eoi = clear + 1;

        bitBuf = 0;
        bitCount = 0;
        blockLen = 0;
        curBits = minCodeSize + 1;
        maxCode = 1 << curBits;
        nextCode = eoi + 1;
        newGeneration();

        output(clear);
        int prefix = pixels[0] & 0xFF;
        for (int i = 1; i < pixels.length; i++) {
            int k = pixels[i] & 0xFF;
            int key = (prefix << 8) | k;
            if (dictGen[key] == generation) {
                prefix = dictCode[key];
                continue;
            }
            output(prefix);
            prefix = k;
            if (nextCode >= 4095) {
                output(clear);
                nextCode = eoi + 1;
                curBits = minCodeSize + 1;
                maxCode = 1 << curBits;
                newGeneration();
            } else {
                dictCode[key] = nextCode++;
                dictGen[key] = generation;
            }
        }
        output(prefix);
        output(eoi);

        if (bitCount > 0) {
            pushByte(bitBuf & 0xFF);
            bitBuf = 0;
            bitCount = 0;
        }
        flushBlock();
        out.write(0); // block terminator
    }

    private void newGeneration() {
        generation++;
        if (generation == Integer.MAX_VALUE) {
            Arrays.fill(dictGen, 0);
            generation = 1;
        }
    }

    private void output(int code) throws IOException {
        bitBuf |= code << bitCount;
        bitCount += curBits;
        while (bitCount >= 8) {
            pushByte(bitBuf & 0xFF);
            bitBuf >>>= 8;
            bitCount -= 8;
        }
        if (nextCode >= maxCode && code <= 4095) {
            curBits++;
            maxCode = 1 << curBits;
        }
    }

    private void pushByte(int b) throws IOException {
        block[blockLen++] = (byte) b;
        if (blockLen == 255) flushBlock();
    }

    private void flushBlock() throws IOException {
        if (blockLen == 0) return;
        out.write(blockLen);
        out.write(block, 0, blockLen);
        blockLen = 0;
    }
}
