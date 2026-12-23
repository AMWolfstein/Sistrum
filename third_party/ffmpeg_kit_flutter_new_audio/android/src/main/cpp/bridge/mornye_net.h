/* Copyright (c) 2026 Mornye. GPL-3.0-or-later. */
#ifndef MORNYE_NET_H
#define MORNYE_NET_H

#ifdef __cplusplus
extern "C" {
#endif

#define MORNYE_NET_READ 1 /* a read failed for good, and none has worked since */
#define MORNYE_NET_OPEN 2 /* the source or a playlist did not open, and none has since */
#define MORNYE_NET_SEGMENT 4 /* a segment of what plays never opened: that part of the stream is missing */
#define MORNYE_NET_PROBE 8 /* the source stalled or broke while its format was being read */

/* What failed for this URL (a path for a local file) since the last call for it; clears it. */
__attribute__((visibility("default"))) int mornye_net_take_lost(const char *url);

#ifdef __cplusplus
}
#endif

#endif
