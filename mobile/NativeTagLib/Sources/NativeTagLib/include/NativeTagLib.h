#pragma once
#include <tag_c.h>
#ifdef __cplusplus
extern "C" {
#endif
int sistrum_set_picture(TagLib_File *file, const char *data, unsigned int size, const char *mime);
int sistrum_bit_depth(const TagLib_AudioProperties *properties);
const char *sistrum_codec(const TagLib_AudioProperties *properties);
#ifdef __cplusplus
}
#endif
