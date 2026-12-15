#pragma once

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

enum { FRAME_SIZE = 256 * 384 * 2 };

typedef struct {
    int fid;
    bool damaged;
    size_t used;
    uint8_t bytes[FRAME_SIZE];
} Frame;

// A payload is one ISO packet or a complete bulk transfer. Some cameras
// signal a boundary with FID only. Publish only whole, contiguous frames.
static bool append_payload(Frame *frame, const uint8_t *packet, size_t length) {
    if (!length) return false;
    if (length < 2 || packet[0] < 2 || packet[0] > length) {
        frame->damaged = true;
        return false;
    }
    int flags = packet[1];
    if ((flags & 1) != frame->fid) {
        frame->fid = flags & 1;
        frame->used = 0;
        frame->damaged = false;
    }
    size_t size = length - packet[0];
    if ((flags & 0x40) || size > FRAME_SIZE - frame->used)
        frame->damaged = true;
    if (!frame->damaged) {
        memcpy(frame->bytes + frame->used, packet + packet[0], size);
        frame->used += size;
    }
    bool complete = !frame->damaged && frame->used == FRAME_SIZE;
    if (complete || (flags & 2)) {
        frame->used = 0;
        frame->damaged = false;
    }
    return complete;
}
