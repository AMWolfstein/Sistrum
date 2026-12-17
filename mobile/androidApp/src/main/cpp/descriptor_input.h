/*
 * FFmpeg input over an already open descriptor. Ordinary paths are opened by
 * FFmpeg as before. A descriptor path is read with pread() from a private
 * duplicate, so the input stays usable after the caller closes its own
 * descriptor and never moves a shared file offset.
 *
 * The analysis target force-includes this header into the unmodified desktop
 * bridge, which routes its avformat_open_input/close_input calls here.
 */
#ifndef SISTRUM_DESCRIPTOR_INPUT_H
#define SISTRUM_DESCRIPTOR_INPUT_H

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavformat/avformat.h>

#include "descriptor_path.h"

typedef struct SistrumDescriptor {
    int fd;
    int64_t offset;
} SistrumDescriptor;

static inline int sistrum_read_packet(void *opaque, uint8_t *buffer, int size) {
    SistrumDescriptor *source = (SistrumDescriptor *)opaque;
    ssize_t count;
    do {
        count = pread(source->fd, buffer, (size_t)size, (off_t)source->offset);
    } while (count < 0 && errno == EINTR);
    if (count < 0) return AVERROR(errno);
    if (count == 0) return AVERROR_EOF;
    source->offset += count;
    return (int)count;
}

static inline int64_t sistrum_seek_packet(void *opaque, int64_t offset, int whence) {
    SistrumDescriptor *source = (SistrumDescriptor *)opaque;
    struct stat info;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE || whence == SEEK_END) {
        if (fstat(source->fd, &info) != 0) return AVERROR(errno);
        if (whence == AVSEEK_SIZE) return info.st_size;
        offset += info.st_size;
    } else if (whence == SEEK_CUR) {
        offset += source->offset;
    } else if (whence != SEEK_SET) {
        return AVERROR(EINVAL);
    }
    if (offset < 0) return AVERROR(EINVAL);
    source->offset = offset;
    return offset;
}

static inline void sistrum_free_input(AVIOContext *io) {
    if (io == NULL) return;
    SistrumDescriptor *source = (SistrumDescriptor *)io->opaque;
    close(source->fd);
    free(source);
    av_freep(&io->buffer);
    avio_context_free(&io);
}

static inline int sistrum_open_input(AVFormatContext **context, const char *path,
                                     const AVInputFormat *format, AVDictionary **options) {
    const int descriptor = sistrum_descriptor_of(path);
    if (descriptor < 0) return avformat_open_input(context, path, format, options);

    SistrumDescriptor *source = (SistrumDescriptor *)malloc(sizeof(*source));
    if (source == NULL) return AVERROR(ENOMEM);
    source->offset = 0;
    source->fd = fcntl(descriptor, F_DUPFD_CLOEXEC, 0);
    if (source->fd < 0) {
        const int error = AVERROR(errno);
        free(source);
        return error;
    }
    const int size = 32 * 1024;
    uint8_t *buffer = (uint8_t *)av_malloc(size);
    AVIOContext *io = buffer == NULL ? NULL : avio_alloc_context(
        buffer, size, 0, source, sistrum_read_packet, NULL, sistrum_seek_packet);
    if (io == NULL) {
        av_free(buffer);
        close(source->fd);
        free(source);
        return AVERROR(ENOMEM);
    }
    if (*context == NULL) *context = avformat_alloc_context();
    if (*context == NULL) {
        sistrum_free_input(io);
        return AVERROR(ENOMEM);
    }
    (*context)->pb = io;
    /* A failed open frees the context but leaves caller-owned I/O. */
    const int result = avformat_open_input(context, path, format, options);
    if (result < 0) sistrum_free_input(io);
    return result;
}

static inline void sistrum_close_input(AVFormatContext **context) {
    AVIOContext *io = NULL;
    if (*context != NULL && (*context)->pb != NULL && (*context)->pb->read_packet == sistrum_read_packet) {
        io = (*context)->pb;
    }
    avformat_close_input(context);
    sistrum_free_input(io);
}

#ifdef SISTRUM_REDIRECT_AVFORMAT_INPUT
#define avformat_open_input sistrum_open_input
#define avformat_close_input sistrum_close_input
#endif

#endif
