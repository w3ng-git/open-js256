package cn.js256.thermal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** UVC VideoStreaming descriptors, including the two vertically stacked planes. */
final class VideoMode {
    final int stream, format, frame, interval, probeLength;

    private VideoMode(int stream, int format, int frame, int interval, int probeLength) {
        this.stream = stream;
        this.format = format;
        this.frame = frame;
        this.interval = interval;
        this.probeLength = probeLength;
    }

    static VideoMode parse(byte[] raw) throws IOException {
        if (raw == null) throw new IOException("无法读取 USB 描述符");
        ByteBuffer data = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int stream = -1, subclass = 0, format = 0, length = 26;
        for (int offset = 0; offset + 2 <= raw.length;) {
            int size = raw[offset] & 255;
            int type = raw[offset + 1] & 255;
            if (size < 2 || size > raw.length - offset) break;
            int p = offset;
            offset += size;
            if (type == 4 && size >= 9) {
                stream = raw[p + 2] & 255;
                subclass = raw[p + 5] == 14 ? raw[p + 6] : 0;
                format = 0;
                continue;
            }
            if (type != 0x24 || size < 3) continue;
            int subtype = raw[p + 2] & 255;
            if (subclass == 1 && subtype == 1 && size >= 5) {
                int version = data.getShort(p + 3) & 0xffff;
                length = version >= 0x150 ? 48 : version >= 0x110 ? 34 : 26;
            }
            if (subclass != 2) continue;
            if (subtype == 4 && size >= 27) {
                format = raw[p + 21] == 16 ? raw[p + 3] & 255 : 0;
            }
            if (subtype != 5 || size < 26 || format == 0) continue;
            if (data.getShort(p + 5) != 256 || data.getShort(p + 7) != 384) continue;
            int interval = data.getInt(p + 21);
            int count = raw[p + 25] & 255;
            if (count > 0 && size >= 26 + 4 * count) {
                int best = Integer.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    int value = data.getInt(p + 26 + 4 * i);
                    if (value >= 322580 && value < best) best = value;
                }
                if (best < Integer.MAX_VALUE) interval = best;
            }
            if (interval <= 0) interval = 400000;
            return new VideoMode(stream, format, raw[p + 3] & 255, interval, length);
        }
        throw new IOException("未找到 256 × 384 的双层视频流");
    }

    byte[] probe(int length) {
        ByteBuffer data = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short) 1).put((byte) format).put((byte) frame).putInt(interval);
        return data.array();
    }
}
