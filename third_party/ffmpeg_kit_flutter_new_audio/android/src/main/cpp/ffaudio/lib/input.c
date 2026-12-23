/*
* Copyright (c) 2025 Odalith
 *
 * ffaudio is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * ffaudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with FFaudio; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA
 */

/*
 * Opening an input and a decoder, the same way for the player, au_probe() and the loudness analysis.
 */

#include "probe.h"
#include "network.h"
#include "globals.h"
#include "libavcodec/avcodec.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#define FD_PREFIX "fdsource:"
#define FD_BUFFER_SIZE 32768

int ff_fd_path_parse(const char *path) {
    if (!path || strncmp(path, FD_PREFIX, strlen(FD_PREFIX)) != 0) return -1;
    const char *p = path + strlen(FD_PREFIX);
    char *end;
    if (*p < '0' || *p > '9') return -1;
    const long fd = strtol(p, &end, 10);
    return *end || fd > INT_MAX ? -1 : (int)fd;
}

char *ff_fd_path_dup(const char *path) {
    const int fd = ff_fd_path_parse(path);
    if (fd < 0) return av_strdup(path);
    const int copy = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (copy < 0) return NULL;
    char *out = av_asprintf(FD_PREFIX "%d", copy);
    if (!out) close(copy);
    return out;
}

void ff_fd_path_close(const char *path) {
    const int fd = ff_fd_path_parse(path);
    if (fd >= 0) close(fd);
}

typedef struct FdSource {
    int fd;
    int64_t pos;
} FdSource;

static int fd_read(void *opaque, uint8_t *buf, const int size) {
    FdSource *s = opaque;
    ssize_t n;
    do n = pread(s->fd, buf, (size_t)size, s->pos);
    while (n < 0 && errno == EINTR);
    if (n < 0) return AVERROR(errno);
    if (n == 0) return AVERROR_EOF;
    s->pos += n;
    return (int)n;
}

static int64_t fd_seek(void *opaque, int64_t offset, int whence) {
    FdSource *s = opaque;
    struct stat st;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE || whence == SEEK_END) {
        if (fstat(s->fd, &st) < 0) return AVERROR(errno);
        if (whence == AVSEEK_SIZE) return st.st_size;
        offset += st.st_size;
    }
    else if (whence == SEEK_CUR) offset += s->pos;
    else if (whence != SEEK_SET) return AVERROR(EINVAL);
    if (offset < 0) return AVERROR(EINVAL);
    return s->pos = offset;
}

static void fd_free(AVIOContext *pb) {
    FdSource *s = pb->opaque;
    close(s->fd);
    av_free(s);
    av_freep(&pb->buffer);
    avio_context_free(&pb);
}

// The context's io_close2: our source, or whatever a demuxer opened by itself
static int fd_io_close(AVFormatContext *ic, AVIOContext *pb) {
    (void)ic;
    if (pb && pb->read_packet == fd_read) {
        fd_free(pb);
        return 0;
    }
    return avio_close(pb);
}

// < 0: not a descriptor that can be read at any offset (closed, a pipe, a socket)
static int fd_open(const int fd, AVIOContext **out) {
    FdSource *s = av_mallocz(sizeof(*s));
    if (!s) return AVERROR(ENOMEM);
    s->fd = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    int ret = s->fd < 0 || lseek(s->fd, 0, SEEK_CUR) < 0 ? AVERROR(errno) : AVERROR(ENOMEM);
    uint8_t *buffer = ret == AVERROR(ENOMEM) ? av_malloc(FD_BUFFER_SIZE) : NULL;
    if (buffer) *out = avio_alloc_context(buffer, FD_BUFFER_SIZE, 0, s, fd_read, NULL, fd_seek);
    if (buffer && *out) return 0;
    av_free(buffer);
    if (s->fd >= 0) close(s->fd);
    av_free(s);
    return ret;
}

int ff_open_input(const char *path, const char *http_headers, const AVIOInterruptCB *interrupt,
                  AVFormatContext **out_ic) {
    *out_ic = NULL;
    AVFormatContext *ic = avformat_alloc_context();
    if (!ic) return AVERROR(ENOMEM);
    if (interrupt && interrupt->callback) ic->interrupt_callback = *interrupt;

    AVIOContext *source = NULL;
    const int fd = ff_fd_path_parse(path);
    if (fd >= 0) {
        const int r = fd_open(fd, &source);
        if (r < 0) {
            avformat_free_context(ic);
            return r;
        }
        ic->pb = source;
        ic->io_close2 = fd_io_close;
    }

    AVDictionary *opts = NULL;
    av_dict_set(&opts, "scan_all_pmts", "1", 0); // MPEG-TS: every program, also those announced late
    network_input_options(&opts, path, http_headers);
    const int ret = avformat_open_input(&ic, path, NULL, &opts); // probed, never chosen by the name; frees ic on failure
    av_dict_free(&opts);
    if (ret < 0) {
        if (source) fd_free(source);
        return ret;
    }
    // Set by the open for a ready-made pb, and would keep the close from calling fd_io_close()
    if (source) ic->flags &= ~AVFMT_FLAG_CUSTOM_IO;
    network_after_open(ic, path);
    *out_ic = ic;
    return 0;
}

int ff_open_audio_input(const char *path, const char *http_headers, const AVIOInterruptCB *interrupt,
                        AVFormatContext **out_ic, int *out_stream, bool *out_chained, FfOpenStep *failed) {
    *out_ic = NULL;
    *out_stream = -1;
    if (out_chained) *out_chained = false;
    *failed = FF_OPEN_INPUT;

    AVFormatContext *ic = NULL;
    int ret = ff_open_input(path, http_headers, interrupt, &ic);
    if (ret < 0) return ret;

    if (ff_input_lacks_audio(ic)) {
        *failed = FF_OPEN_NO_AUDIO;
        ret = AVERROR_STREAM_NOT_FOUND;
        goto fail;
    }
    if ((ret = avformat_find_stream_info(ic, NULL)) < 0) {
        *failed = FF_OPEN_STREAM_INFO;
        goto fail;
    }
    // A chained Ogg file (parts one after another): FFmpeg's duration is its last part's. Looked at once here (it
    // reads the file's last 64 KB), the callers get the answer
    int64_t chained_duration;
    const bool chained = ff_ogg_chain_info(ic, path, &chained_duration);
    if (chained_duration != AV_NOPTS_VALUE) ic->duration = chained_duration;

    const int st = av_find_best_stream(ic, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (st < 0) {
        *failed = FF_OPEN_NO_AUDIO;
        ret = st;
        goto fail;
    }
    for (unsigned int i = 0; i < ic->nb_streams; i++)
        ic->streams[i]->discard = (int)i == st ? AVDISCARD_DEFAULT : AVDISCARD_ALL;

    *failed = FF_OPEN_OK;
    *out_ic = ic;
    *out_stream = st;
    if (out_chained) *out_chained = chained;
    return 0;

fail:
    avformat_close_input(&ic);
    return ret;
}

int ff_open_decoder(const AVStream *st, const int threads, AVCodecContext **out) {
    *out = NULL;
    const AVCodec *codec = avcodec_find_decoder(st->codecpar->codec_id);
    if (!codec) return AVERROR_DECODER_NOT_FOUND;
    AVCodecContext *dec = avcodec_alloc_context3(codec);
    if (!dec) return AVERROR(ENOMEM);
    int ret = avcodec_parameters_to_context(dec, st->codecpar);
    if (ret >= 0) {
        dec->pkt_timebase = st->time_base;
        char n[16];
        snprintf(n, sizeof(n), "%d", threads > 0 ? threads : 1);
        AVDictionary *opts = NULL;
        av_dict_set(&opts, "threads", n, 0);
        ret = avcodec_open2(dec, codec, &opts);
        av_dict_free(&opts);
    }
    if (ret < 0) {
        avcodec_free_context(&dec);
        return ret;
    }
    *out = dec;
    return 0;
}
