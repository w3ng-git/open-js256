#include "frame.h"
#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <time.h>

// Android's Java USB API cannot queue isochronous transfers. Use the fd
// granted by UsbManager, with one owner of the submission/completion queue.
enum { QUEUE_SIZE = 8, ISO_PACKETS = 32 };

static long long millis(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static int submit(int fd, struct usbdevfs_urb *urb, int endpoint, int size, bool iso) {
    urb->type = iso ? USBDEVFS_URB_TYPE_ISO : USBDEVFS_URB_TYPE_BULK;
    urb->endpoint = endpoint;
    urb->flags = iso ? USBDEVFS_URB_ISO_ASAP : 0;
    urb->number_of_packets = iso ? ISO_PACKETS : 0;
    urb->buffer_length = iso ? size * ISO_PACKETS : size;
    for (int i = 0; i < urb->number_of_packets; i++)
        urb->iso_frame_desc[i].length = size;
    return ioctl(fd, USBDEVFS_SUBMITURB, urb);
}

JNIEXPORT jint JNICALL Java_cn_js256_thermal_UsbStream_readPackets(
        JNIEnv *env, jobject self, jint fd, jint endpoint, jint size, jboolean iso) {
    if (fd < 0 || !(endpoint & 0x80) || size < 2 || size > (iso ? 3072 : 1048576))
        return -EINVAL;
    jclass cls = (*env)->GetObjectClass(env, self);
    jmethodID accept = (*env)->GetMethodID(env, cls, "onFrame", "([B)V");
    jfieldID stopped = (*env)->GetFieldID(env, cls, "stopped", "Z");
    jbyteArray bytes = (*env)->NewByteArray(env, FRAME_SIZE);
    if (!accept || !stopped || !bytes) return -ENOMEM;

    Frame *frame = calloc(1, sizeof(Frame));
    if (!frame) return -ENOMEM;
    frame->fid = -1;
    struct usbdevfs_urb *queue[QUEUE_SIZE] = {0};
    int error = 0;
    for (int i = 0; i < QUEUE_SIZE; i++) {
        queue[i] = calloc(1, sizeof(*queue[i]) + ISO_PACKETS * sizeof(struct usbdevfs_iso_packet_desc));
        if (!queue[i] || !(queue[i]->buffer = malloc(iso ? size * ISO_PACKETS : size))) {
            error = -ENOMEM;
            goto cleanup;
        }
        if (submit(fd, queue[i], endpoint, size, iso) < 0) {
            error = -errno;
            goto cleanup;
        }
    }

    struct pollfd pollfd = {.fd = fd, .events = POLLOUT};
    long long last = millis();
    while (!(*env)->GetBooleanField(env, self, stopped)) {
        if (millis() - last > 4000) {
            error = -ETIMEDOUT;
            break;
        }
        int ready = poll(&pollfd, 1, 100);
        if (!ready || (ready < 0 && errno == EINTR)) continue;
        if (ready < 0 || (pollfd.revents & (POLLERR | POLLHUP | POLLNVAL))) {
            error = ready < 0 ? -errno : -ENODEV;
            break;
        }
        struct usbdevfs_urb *urb = NULL;
        if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &urb) < 0) {
            if (errno == EAGAIN || errno == EINTR) continue;
            error = -errno;
            break;
        }
        if (urb->status && urb->status != -EXDEV) {
            error = urb->status;
            break;
        }
        for (int i = 0; i < (iso ? ISO_PACKETS : 1); i++) {
            size_t n = iso ? urb->iso_frame_desc[i].actual_length : (unsigned)urb->actual_length;
            if (n > (unsigned)size || (iso && urb->iso_frame_desc[i].status)) {
                frame->damaged = true;
                continue;
            }
            if (!append_payload(frame, (uint8_t *)urb->buffer + i * size, n)) continue;
            last = millis();
            (*env)->SetByteArrayRegion(env, bytes, 0, FRAME_SIZE, (jbyte *)frame->bytes);
            if ((*env)->ExceptionCheck(env)) goto cleanup;
            (*env)->CallVoidMethod(env, self, accept, bytes);
            if ((*env)->ExceptionCheck(env)) goto cleanup;
        }
        if (submit(fd, urb, endpoint, size, iso) < 0) {
            error = -errno;
            break;
        }
    }

cleanup:
    for (int i = 0; i < QUEUE_SIZE; i++) {
        if (queue[i]) ioctl(fd, USBDEVFS_DISCARDURB, queue[i]);
    }
    struct usbdevfs_urb *done;
    while (ioctl(fd, USBDEVFS_REAPURBNDELAY, &done) == 0) {}
    // Bulk UVC streams stop via CLEAR_FEATURE(ENDPOINT_HALT). Reset the
    // host's data toggle too, before releasing the claimed interface.
    if (!iso && error != -ENODEV) {
        unsigned int address = (unsigned int)endpoint;
        ioctl(fd, USBDEVFS_CLEAR_HALT, &address);
    }
    for (int i = 0; i < QUEUE_SIZE; i++) {
        if (queue[i]) free(queue[i]->buffer);
        free(queue[i]);
    }
    free(frame);
    return error;
}
