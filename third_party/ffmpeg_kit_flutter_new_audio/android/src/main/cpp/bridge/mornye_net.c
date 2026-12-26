/*
 * What FFaudio does not do for a network source: give up on it in bounded time (FFmpeg's retry loops
 * nest, and a silent server is waited for again and again), say that it was given up (FFaudio ends such a
 * stream as finished, since avio_feof() is true after an I/O error too), and end a response without a
 * length when it ends (FFmpeg's reconnects would start it again from the beginning).
 * Linked into libffaudio with --wrap on the avformat calls below.
 * Copyright (c) 2026 Mornye. GPL-3.0-or-later.
 */
#include "mornye_net.h"

#include <ffaudio.h>
#include <libavformat/avformat.h>
#include <libavutil/opt.h>
#include <libavutil/time.h>
#include <limits.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

/* The engine has a playing and a queued track; the rest is room for decoders. */
#define KEPT 8

/*
 * Microseconds without any progress after which a source is lost. A file heals after an outage of up
 * to about 10 s: FFmpeg asks again after 0, 1, 3 and 7 s, and a silent connection is replaced after
 * 10 s. An HLS segment is retried less (SEGMENT_WAIT).
 */
#define GIVE_UP 15000000
/* A live HLS playlist is read again only about once per segment. */
#define GIVE_UP_HLS 35000000
/* The app's relay retries a station itself and ends the response when it gives up; its word counts. */
#define GIVE_UP_RELAY 90000000

/* HLS playlists (variants) of a source that are told apart. */
#define PLAYLISTS 32
/* Segments and keys of a source that are open at once: two inputs per playlist, and a few more. */
#define PARTS (2 * PLAYLISTS + 8)

/*
 * The longest wait between two tries: a segment is asked for again after 0, 1 and 3 s; a key, or a
 * playlist whose address does not say so, after 0 and 1 s, since a dead backup playlist must not use
 * up the time of the whole source.
 */
#define SEGMENT_WAIT 3
#define KEY_WAIT 1
/* An AES-128 key, and how much longer a body may be and still be taken for one (a line end). */
#define KEY_BYTES 16
#define KEY_SPARE 2

/* A segment or key that is being read; what it lacks is judged when it is closed. */
typedef struct {
    AVIOContext *pb;
    char *url;
    int64_t offset;
    int after;                        /* see Deadline.playlist */
    uintptr_t at;                     /* for a key or playlist: where it was opened into (see is_local) */
    int64_t length;                   /* of a byte range of a file, else 0 */
    int encrypted;                    /* decrypted */
} Part;

/* The deadline of one network source; it sits in front of FFaudio's own interrupt callback. */
typedef struct {
    AVIOInterruptCB caller;
    AVFormatContext *ic;
    int64_t limit, since, bytes; /* since: when the present wait began, 0 when nothing is waited for */
    int expired;                 /* until a seek */
    int opening, chosen;         /* inside avformat_open_input; the played streams are known */
    /* Where FFmpeg's HLS reader opens each playlist's segments, and the last stream made before that playlist. */
    struct { uintptr_t at; int after; } playlist[PLAYLISTS];
    int playlists;
    Part part[PARTS];
    uintptr_t playlists_at;           /* where FFmpeg's HLS reader opens the variant playlists into */
    int unreachable;                  /* a seek in the source failed while it was opened */
    int64_t (*seek)(void *, int64_t, int); /* the source's own, while it is opened */
} Deadline;

static int waited_too_long(void *opaque) {
    Deadline *d = opaque;
    if (d->caller.callback && d->caller.callback(d->caller.opaque)) return 1;
    if (d->expired) return 1;
    const int64_t now = av_gettime_relative();
    const int64_t bytes = d->ic->pb ? d->ic->pb->bytes_read : 0;
    if (bytes != d->bytes || !d->since) {
        d->bytes = bytes;
        d->since = now;
    } else if (now - d->since > d->limit) {
        d->expired = 1;
    }
    return d->expired;
}

static Deadline *deadline_of(const AVFormatContext *ic) {
    return ic && ic->interrupt_callback.callback == waited_too_long ? ic->interrupt_callback.opaque : NULL;
}

static void waiting(Deadline *d) {
    if (d && !d->since) d->since = av_gettime_relative();
}

static void progressed(Deadline *d) {
    if (d) d->since = 0;
}

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
/*
 * A segment or key that is lacking, and the playlist it belongs to (see Deadline; INT_MAX: a played one).
 * at: of a key or playlist, where it was opened into (see is_local); 0 for a segment.
 */
typedef struct { char *url; int64_t offset; int after; uintptr_t at; } Missed;
/* failed holds MORNYE_NET_SEGMENT only for segments that there was no memory to list. */
static struct { char *url; int failed, count, room; Missed *missed; } kept[KEPT];
static int next;
static int (*default_open)(AVFormatContext *, AVIOContext **, const char *, int, AVDictionary **);
static int (*default_close)(AVFormatContext *, AVIOContext *);

static int find(const char *url) {
    for (int i = 0; i < KEPT; i++) {
        if (kept[i].url && strcmp(kept[i].url, url) == 0) return i;
    }
    return -1;
}

static void forget(int i, int segment) {
    free(kept[i].missed[segment].url);
    kept[i].missed[segment] = kept[i].missed[--kept[i].count];
}

static void release(int i) {
    while (kept[i].count) forget(i, 0);
    free(kept[i].missed);
    free(kept[i].url);
    kept[i].missed = NULL;
    kept[i].room = 0;
    kept[i].url = NULL;
    kept[i].failed = 0;
}

/* The place kept for this source, which it takes from the oldest if it has none. Under the lock. */
static int place(const char *url) {
    int i = find(url);
    if (i >= 0) return i;
    i = next;
    next = (next + 1) % KEPT;
    release(i);
    kept[i].url = strdup(url);
    return i;
}

static void mark(const char *url, int what, int failed) {
    pthread_mutex_lock(&lock);
    const int i = failed ? place(url) : find(url);
    if (i >= 0) {
        kept[i].failed = failed ? kept[i].failed | what : kept[i].failed & ~what;
        if (!failed && (what & MORNYE_NET_SEGMENT)) {
            while (kept[i].count) forget(i, 0);
        }
    }
    pthread_mutex_unlock(&lock);
}

static int missed_at(int i, const char *url, int64_t offset) {
    for (int m = 0; m < kept[i].count; m++) {
        if (kept[i].missed[m].offset == offset && strcmp(kept[i].missed[m].url, url) == 0) return m;
    }
    return -1;
}

static void miss(const char *source, const char *url, int64_t offset, int after, uintptr_t at) {
    pthread_mutex_lock(&lock);
    const int i = place(source);
    if (missed_at(i, url, offset) < 0) {
        if (kept[i].count == kept[i].room) {
            Missed *more = realloc(kept[i].missed, (kept[i].room + 16) * sizeof(*more));
            if (more) {
                kept[i].missed = more;
                kept[i].room += 16;
            }
        }
        if (kept[i].count < kept[i].room) {
            kept[i].missed[kept[i].count++] = (Missed){strdup(url), offset, after, at};
        } else {
            kept[i].failed |= MORNYE_NET_SEGMENT;
        }
    }
    pthread_mutex_unlock(&lock);
}

/* It was read on a later try: nothing of it is missing. */
static void found(const char *source, const char *url, int64_t offset) {
    pthread_mutex_lock(&lock);
    const int i = find(source);
    const int m = i < 0 ? -1 : missed_at(i, url, offset);
    if (m >= 0) forget(i, m);
    pthread_mutex_unlock(&lock);
}

/* Whether any stream of the playlist that was read after stream `after` is played; true if unknown. */
static int is_played(const AVFormatContext *ic, int after) {
    int playlist = INT_MAX, played = 0;
    for (unsigned int i = 0; i < ic->nb_streams; i++) {
        const AVStream *stream = ic->streams[i];
        if (stream->id <= after || stream->id > playlist) continue;
        if (stream->id < playlist) played = 0;
        playlist = stream->id;
        if (stream->discard != AVDISCARD_ALL) played = 1;
    }
    return playlist == INT_MAX || played;
}

/*
 * A master playlist's other variants are read while it opens: what they lack is not missed. One that did
 * not open is told from a key, if its address does not say what it is, by where it was opened into: the
 * same place as the variants that did.
 */
static void drop_unplayed(const AVFormatContext *ic, uintptr_t playlists_at) {
    pthread_mutex_lock(&lock);
    const int i = find(ic->url);
    /* A playlist that did not open has no streams, so it is not the one that plays. */
    if (i >= 0) kept[i].failed &= ~MORNYE_NET_OPEN;
    for (int m = i < 0 ? -1 : kept[i].count - 1; m >= 0; m--) {
        const int after = kept[i].missed[m].after;
        if ((after != INT_MAX && !is_played(ic, after))
                || (after < 0 && playlists_at && kept[i].missed[m].at == playlists_at)) forget(i, m);
    }
    pthread_mutex_unlock(&lock);
}

/*
 * The playlist whose reader opens a segment into pb. FFmpeg's HLS reader keeps two such fields per
 * playlist, a few words apart, and reads each playlist first right after the streams of the ones before.
 */
static int playlist_of(Deadline *d, AVIOContext *const *pb, int opened) {
    const uintptr_t at = (uintptr_t)pb;
    int i = 0;
    while (i < d->playlists && (at > d->playlist[i].at ? at - d->playlist[i].at : d->playlist[i].at - at) >= 256) i++;
    if (i < d->playlists) return d->playlist[i].after;
    if (!d->opening) return INT_MAX;
    const int after = d->ic->nb_streams ? d->ic->streams[d->ic->nb_streams - 1]->id : -1;
    /* A key is opened from elsewhere, so only a segment says where its playlist reads. */
    if (opened && i < PLAYLISTS) {
        d->playlist[i].at = at;
        d->playlist[i].after = after;
        d->playlists++;
    }
    return after;
}

int mornye_net_take_lost(const char *url) {
    pthread_mutex_lock(&lock);
    const int i = find(url);
    int failed = 0;
    if (i >= 0) {
        failed = kept[i].failed | (kept[i].count ? MORNYE_NET_SEGMENT : 0);
        release(i);
    }
    pthread_mutex_unlock(&lock);
    return failed;
}

/* An http response without a length that is not a station's: its end is the end of the source. */
static int ends_with_its_body(AVIOContext *pb) {
    uint8_t *icy = NULL;
    if (!pb || avio_size(pb) >= 0 ||
        av_opt_get(pb, "icy_metadata_headers", AV_OPT_SEARCH_CHILDREN, &icy) < 0) return 0;
    const int station = icy && icy[0];
    av_free(icy);
    return !station;
}

/* StreamRelay.isLiveAddress: http://127.0.0.1:<port>/<32 hex digits>/live.<extension> */
static int is_relayed_station(const char *url) {
    static const char host[] = "http://127.0.0.1:";
    if (strncmp(url, host, sizeof(host) - 1) != 0) return 0;
    const char *path = strchr(url + sizeof(host) - 1, '/');
    return path && strspn(path + 1, "0123456789abcdef") == 32 && strncmp(path + 33, "/live.", 6) == 0;
}

static int is_playlist(const char *url) {
    const size_t length = strcspn(url, "?#");
    return (length > 5 && strncasecmp(url + length - 5, ".m3u8", 5) == 0)
            || (length > 4 && strncasecmp(url + length - 4, ".m3u", 4) == 0);
}

/*
 * Whether pb is a local of FFmpeg's HLS reader, a few frames up this thread's stack: it opens keys and
 * playlists into one, and segments into a field of their playlist.
 */
static int is_local(AVIOContext *const *pb) {
    return (uintptr_t)pb - (uintptr_t)__builtin_frame_address(0) < 65536;
}

/*
 * FFmpeg asks again for a segment or key that breaks off or is refused for a moment. Unless told that
 * the server has byte ranges it would not without Accept-Ranges, or would from the start and repeat.
 * Told so, it asks from where it was, and fails if the answer starts elsewhere.
 */
static void retry(AVDictionary **options, int longest) {
    av_dict_set(options, "reconnect", "1", 0);
    av_dict_set(options, "seekable", "1", 0);
    av_dict_set_int(options, "reconnect_delay_max", longest, 0);
    av_dict_set(options, "reconnect_on_network_error", "1", 0);
    av_dict_set(options, "reconnect_on_http_error", "5xx", 0);
}

static void watch(Deadline *d, const Part *part) {
    for (int i = 0; d && i < PARTS; i++) {
        if (d->part[i].pb) continue;
        d->part[i] = *part;
        d->part[i].url = strdup(part->url);
        if (!d->part[i].url) d->part[i].pb = NULL;
        return;
    }
}

/*
 * Whether a segment that is closed lacks its end. FFmpeg's HLS reader goes on to the next one without a
 * word, and its decryption takes a broken connection for the end of the data: an encrypted segment is
 * then only known by having fewer bytes than the server said (a padding is at most a block).
 */
static int is_cut_short(AVIOContext *pb, const Part *part) {
    const int error = pb->error;
    if (error == AVERROR_EXIT) return 0;
    if (part->encrypted) {
        /* avio_size() of a byte range is that of the whole file. */
        const int64_t size = !pb->eof_reached ? 0 : part->length ? part->length : avio_size(pb);
        if (size > 0 && avio_tell(pb) < size - KEY_BYTES) return 1;
    }
    if (error >= 0 || error == AVERROR_EOF || error == AVERROR(EAGAIN)) return 0;
    /* FFmpeg calls the end of a response without a length an I/O error. */
    return !(error == AVERROR(EIO) && avio_size(pb) < 0);
}

static void judge(const AVFormatContext *ic, Deadline *d, AVIOContext *pb, const Part *part) {
    if (!part->at) {
        if (is_cut_short(pb, part)) miss(ic->url, part->url, part->offset, part->after, 0);
        return;
    }
    /* A key is read for its 16 bytes and no further; a playlist is read to its end. */
    const int64_t read = avio_tell(pb);
    if (read > KEY_BYTES) {
        if (d->opening && part->after < 0) d->playlists_at = part->at;
        found(ic->url, part->url, part->offset);
    } else if (read < KEY_BYTES || avio_size(pb) > KEY_BYTES + KEY_SPARE) {
        miss(ic->url, part->url, part->offset, part->after, part->at);
    }
}

static int close_source(AVFormatContext *ic, AVIOContext *pb) {
    Deadline *d = deadline_of(ic);
    for (int i = 0; d && pb && i < PARTS; i++) {
        if (d->part[i].pb != pb) continue;
        if (ic->url) judge(ic, d, pb, &d->part[i]);
        free(d->part[i].url);
        d->part[i].pb = NULL;
    }
    return default_close(ic, pb);
}

static __thread Deadline *opening_source;

/* A failed seek while a source is opened: what then cannot be read is lost, not unknown. */
static int64_t watched_seek(void *opaque, int64_t offset, int whence) {
    Deadline *d = opening_source;
    const int64_t result = d->seek(opaque, offset, whence);
    if (result < 0 && whence != AVSEEK_SIZE && result != AVERROR(ENOSYS) && result != AVERROR_EXIT) {
        d->unreachable = 1;
    }
    return result;
}

/* Every source a network track opens, its HLS segments included. */
static int open_source(AVFormatContext *ic, AVIOContext **pb, const char *url, int flags,
                       AVDictionary **options) {
    /* The part of a segment file that is one segment. */
    const AVDictionaryEntry *from = options ? av_dict_get(*options, "offset", NULL, 0) : NULL;
    const int64_t offset = from ? strtoll(from->value, NULL, 10) : 0;
    const AVDictionaryEntry *to = options ? av_dict_get(*options, "end_offset", NULL, 0) : NULL;
    Deadline *deadline = deadline_of(ic);
    Part part = {
        .offset = offset,
        .at = is_local(pb) ? (uintptr_t)pb : 0,
        .length = to ? strtoll(to->value, NULL, 10) - offset : 0,
        .encrypted = strncmp(url, "crypto", 6) == 0,
    };
    const int source = ic->url && strcmp(url, ic->url) == 0;
    /* A segment, a key, or a playlist whose address does not say so. */
    const int piece = ic->url && !source && !is_playlist(url);
    AVDictionary *unchanged = NULL;
    if (piece && options) {
        if (part.encrypted) av_dict_copy(&unchanged, *options, 0);
        retry(options, part.at ? KEY_WAIT : SEGMENT_WAIT);
    }
    int result = default_open(ic, pb, url, flags, options);
    /*
     * A body without a length is from a server that has no byte ranges: what is asked for again may come
     * from the start and repeat. FFmpeg's decryption hides the connection, so it is opened once more.
     */
    if (result >= 0 && unchanged && avio_size(*pb) < 0) {
        default_close(ic, *pb);
        *pb = NULL;
        result = default_open(ic, pb, url, flags, &unchanged);
    }
    av_dict_free(&unchanged);
    if (ic->url && result != AVERROR_EXIT) {
        if (!piece) {
            /* A playlist is asked for again. */
            mark(ic->url, MORNYE_NET_OPEN, result < 0);
            if (deadline && deadline->opening && !source && !ic->nb_streams && part.at && result >= 0) {
                deadline->playlists_at = part.at;
            }
        } else {
            part.after = deadline ? playlist_of(deadline, pb, result >= 0 && !part.at) : INT_MAX;
            if (result < 0) {
                miss(ic->url, url, offset, part.after, part.at);
            } else {
                /* A key that comes later does not bring back the segment it cost, so only its close tells. */
                if (!part.at) found(ic->url, url, offset);
                part.pb = *pb;
                part.url = (char *)url;
                watch(deadline, &part);
            }
        }
    }
    if (result >= 0) progressed(deadline);
    /*
     * FFmpeg asks for a range from the start, so a body without a length is from a server that has none.
     * A segment is never a station, whatever its headers say.
     */
    if (result >= 0 && (piece ? avio_size(*pb) < 0 : ends_with_its_body(*pb))) {
        av_opt_set(*pb, "reconnect", "0", AV_OPT_SEARCH_CHILDREN);
        av_opt_set(*pb, "reconnect_streamed", "0", AV_OPT_SEARCH_CHILDREN);
    }
    if (result >= 0 && source && deadline && deadline->opening && (*pb)->seek) {
        deadline->seek = (*pb)->seek;
        (*pb)->seek = watched_seek;
    }
    return result;
}

static void discard(Deadline *d) {
    for (int i = 0; d && i < PARTS; i++) {
        if (d->part[i].pb) free(d->part[i].url);
    }
    free(d);
}

static int is_web_url(const char *url) {
    return strncasecmp(url, "http://", 7) == 0 || strncasecmp(url, "https://", 8) == 0;
}

int __real_avformat_open_input(AVFormatContext **ic, const char *url, const AVInputFormat *format,
                               AVDictionary **options);

int __wrap_avformat_open_input(AVFormatContext **ic, const char *url, const AVInputFormat *format,
                               AVDictionary **options) {
    Deadline *deadline = NULL;
    if (ic && *ic && url && au_is_network_url(url)) {
        deadline = calloc(1, sizeof(*deadline));
        if (!deadline) return AVERROR(ENOMEM);
        deadline->caller = (*ic)->interrupt_callback;
        deadline->ic = *ic;
        deadline->limit = GIVE_UP;
        /* Before the open: every connection keeps its own copy of the callback. */
        (*ic)->interrupt_callback = (AVIOInterruptCB){waited_too_long, deadline};
        if (options && is_relayed_station(url)) {
            deadline->limit = GIVE_UP_RELAY;
            av_dict_set(options, "reconnect", "0", 0);
            av_dict_set(options, "reconnect_streamed", "0", 0);
            av_dict_set(options, "reconnect_max_retries", "0", 0);
            av_dict_set(options, "reconnect_on_http_error", NULL, 0);
            av_dict_set_int(options, "rw_timeout", GIVE_UP_RELAY, 0);
            av_dict_set_int(options, "timeout", GIVE_UP_RELAY, 0);
        }
        pthread_mutex_lock(&lock);
        default_open = (*ic)->io_open;
        pthread_mutex_unlock(&lock);
        (*ic)->io_open = open_source;
        pthread_mutex_lock(&lock);
        default_close = (*ic)->io_close2;
        pthread_mutex_unlock(&lock);
        (*ic)->io_close2 = close_source;
        /* FFmpeg 9.1 aborts in hls.c when a reused connection loses the last segments. */
        if (options) av_dict_set(options, "http_persistent", "0", 0);
        /*
         * HLS segments need not be named like media. This drops only FFmpeg's check of their names, and only
         * for a web source: what a playlist may open is still held to FFaudio's protocol list.
         */
        if (options && is_web_url(url)) av_dict_set(options, "extension_picky", "0", 0);
    }
    waiting(deadline);
    if (deadline) deadline->opening = 1;
    Deadline *const outer = opening_source;
    opening_source = deadline;
    int result = __real_avformat_open_input(ic, url, format, options);
    opening_source = outer;
    if (!deadline) return result;
    if (result >= 0) {
        deadline->opening = 0;
        if ((*ic)->pb && (*ic)->pb->seek == watched_seek) (*ic)->pb->seek = deadline->seek;
        progressed(deadline);
        if (strstr((*ic)->iformat->name, "hls")) deadline->limit = GIVE_UP_HLS;
        return result;
    }
    if (deadline->expired || (deadline->unreachable && result == AVERROR_INVALIDDATA)) {
        result = AVERROR(ETIMEDOUT);
    }
    discard(deadline); /* the failed open has freed the context */
    return result;
}

int __real_avformat_find_stream_info(AVFormatContext *ic, AVDictionary **options);

int __wrap_avformat_find_stream_info(AVFormatContext *ic, AVDictionary **options) {
    Deadline *deadline = deadline_of(ic);
    waiting(deadline);
    const int result = __real_avformat_find_stream_info(ic, options);
    if (!deadline) return result;
    /* A stream that stalled or broke here may look like a format that is not known. */
    const int error = ic->pb ? ic->pb->error : 0;
    if (ic->url && (deadline->expired || (error < 0 && error != AVERROR_EOF && error != AVERROR_EXIT
            && !(error == AVERROR(EIO) && ends_with_its_body(ic->pb))))) {
        mark(ic->url, MORNYE_NET_PROBE, 1);
    }
    if (deadline->expired) return result < 0 ? AVERROR(ETIMEDOUT) : result;
    progressed(deadline);
    return result;
}

int __real_avformat_seek_file(AVFormatContext *ic, int stream, int64_t min, int64_t ts, int64_t max, int flags);

int __wrap_avformat_seek_file(AVFormatContext *ic, int stream, int64_t min, int64_t ts, int64_t max, int flags) {
    Deadline *deadline = deadline_of(ic);
    if (deadline) {
        /* Another part of the source: it gets its own time, and what failed before no longer counts. */
        deadline->expired = 0;
        deadline->since = av_gettime_relative();
    }
    if (ic->url) mark(ic->url, MORNYE_NET_READ | MORNYE_NET_OPEN | MORNYE_NET_SEGMENT, 0);
    const int result = __real_avformat_seek_file(ic, stream, min, ts, max, flags);
    if (deadline && !deadline->expired) progressed(deadline);
    return result;
}

void __real_avformat_close_input(AVFormatContext **ic);

void __wrap_avformat_close_input(AVFormatContext **ic) {
    Deadline *deadline = ic ? deadline_of(*ic) : NULL;
    __real_avformat_close_input(ic);
    discard(deadline);
}

int __real_av_read_frame(AVFormatContext *ic, AVPacket *packet);

/* The source whose last read on this thread failed although there was no I/O error. */
static __thread const AVFormatContext *failing;

int __wrap_av_read_frame(AVFormatContext *ic, AVPacket *packet) {
    Deadline *deadline = deadline_of(ic);
    if (deadline && !deadline->chosen && ic->url) {
        /* FFaudio has discarded the streams it does not play before it first reads. */
        deadline->chosen = 1;
        drop_unplayed(ic, deadline->playlists_at);
    }
    waiting(deadline);
    const int result = __real_av_read_frame(ic, packet);
    if (result >= 0 || result == AVERROR(EAGAIN)) progressed(deadline);
    if (!ic->url) return result;
    if (result < 0 && deadline && deadline->expired) {
        /* FFmpeg may call the interrupted read an end of file. */
        if (ic->pb) ic->pb->error = AVERROR(ETIMEDOUT);
        mark(ic->url, MORNYE_NET_READ, 1);
        return AVERROR(ETIMEDOUT);
    }
    if (result >= 0) {
        if (failing == ic) {
            failing = NULL;
            mark(ic->url, MORNYE_NET_READ, 0);
        }
        /* It reads again (a later retry worked, or a seek). avio keeps the old error, which would count as a
           new one at the end. While eof_reached is set, these are packets from before the failure. */
        if (ic->pb && ic->pb->error && !ic->pb->eof_reached) {
            ic->pb->error = 0;
            mark(ic->url, MORNYE_NET_READ, 0);
        }
        return result;
    }
    const int error = ic->pb ? ic->pb->error : 0;
    if (error == 0 && result != AVERROR_EOF && result != AVERROR_EXIT && result != AVERROR(EAGAIN)
            && ic->pb && !ic->pb->eof_reached) {
        /* The data itself cannot be read: not an I/O failure, and not a file that is short. */
        failing = ic;
        mark(ic->url, MORNYE_NET_READ, 1);
        return result;
    }
    if (error >= 0 || error == AVERROR_EOF || error == AVERROR_EXIT || error == AVERROR(EAGAIN)) return result;
    /* FFmpeg calls the end of a response without a length an I/O error. A reset or a timeout has its own. */
    if (error == AVERROR(EIO) && ends_with_its_body(ic->pb)) {
        ic->pb->error = 0;
        return AVERROR_EOF;
    }
    mark(ic->url, MORNYE_NET_READ, 1);
    return result;
}
