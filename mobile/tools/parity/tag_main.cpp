/*
 * Reference TagLib CLI. Calls the unmodified NativeTagLib shim from the pinned
 * original commit and prints one deterministic JSON object with the raw tag
 * properties, audio properties and artwork metadata. finish_tags.py applies the
 * field fallbacks from the original TagLibMetadataExtractor.swift.
 */
#include <sys/stat.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#include <tag_c.h>

#include "NativeTagLib.h"

static std::string json_string(const char *value) {
    std::string out = "\"";
    for (const unsigned char *p = reinterpret_cast<const unsigned char *>(value ? value : ""); *p; ++p) {
        switch (*p) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (*p < 0x20) {
                    char escaped[7];
                    std::snprintf(escaped, sizeof(escaped), "\\u%04x", *p);
                    out += escaped;
                } else {
                    out += static_cast<char>(*p);
                }
        }
    }
    out += "\"";
    return out;
}

int main(int argc, char **argv) {
    if (argc < 2 || argc > 3) {
        std::fprintf(stderr, "usage: tagd <audio-file> [artwork-output]\n");
        return 2;
    }
    TagLib_File *file = taglib_file_new(argv[1]);
    if (!file) {
        std::fprintf(stderr, "taglib_file_new failed for %s\n", argv[1]);
        return 3;
    }
    TagLib_AudioProperties *audio = const_cast<TagLib_AudioProperties *>(taglib_file_audioproperties(file));
    if (taglib_file_is_valid(file) == 0 || !audio) {
        std::fprintf(stderr, "invalid or unreadable file: %s\n", argv[1]);
        taglib_file_free(file);
        return 4;
    }

    std::map<std::string, std::vector<std::string>> properties;
    if (char **keys = taglib_property_keys(file)) {
        for (int index = 0; keys[index]; ++index) {
            std::vector<std::string> values;
            if (char **list = taglib_property_get(file, keys[index])) {
                for (int offset = 0; list[offset]; ++offset) values.emplace_back(list[offset]);
                taglib_property_free(list);
            }
            properties[keys[index]] = std::move(values);
        }
        taglib_property_free(keys);
    }

    struct stat status {};
    if (stat(argv[1], &status) != 0) status.st_size = 0;
    const char *extension = std::strrchr(argv[1], '.');
    extension = extension ? extension + 1 : "";

    std::printf("{\n");
    std::printf("  \"file\": %s,\n", json_string(argv[1]).c_str());
    std::printf("  \"fileSize\": %lld,\n", static_cast<long long>(status.st_size));
    std::printf("  \"format\": %s,\n", json_string(extension).c_str());

    std::printf("  \"properties\": {");
    bool first_key = true;
    for (const auto &entry : properties) {
        std::printf("%s\n    %s: [", first_key ? "" : ",", json_string(entry.first.c_str()).c_str());
        first_key = false;
        for (size_t index = 0; index < entry.second.size(); ++index) {
            std::printf("%s%s", index ? ", " : "", json_string(entry.second[index].c_str()).c_str());
        }
        std::printf("]");
    }
    std::printf("%s},\n", first_key ? "" : "\n  ");

    std::printf("  \"audio\": {\n");
    std::printf("    \"duration\": %lld,\n", static_cast<long long>(taglib_audioproperties_length(audio)));
    std::printf("    \"bitrate\": %lld,\n", static_cast<long long>(taglib_audioproperties_bitrate(audio)));
    std::printf("    \"sampleRate\": %lld,\n", static_cast<long long>(taglib_audioproperties_samplerate(audio)));
    // This tool links the unmodified pinned shim from e03ae81, which exports airmedy_*.
    std::printf("    \"bitDepth\": %d,\n", airmedy_bit_depth(audio));
    std::printf("    \"codec\": %s\n", json_string(airmedy_codec(audio)).c_str());
    std::printf("  },\n");

    TagLib_Complex_Property_Picture_Data picture {};
    std::vector<unsigned char> artwork;
    std::string mime;
    if (TagLib_Complex_Property_Attribute ***pictures = taglib_complex_property_get(file, "PICTURE")) {
        if (pictures[0] != nullptr) {
            taglib_picture_from_complex_property(pictures, &picture);
            if (picture.size > 0 && picture.size <= 32 * 1024 * 1024 && picture.data != nullptr) {
                artwork.assign(picture.data, picture.data + picture.size);
                mime = picture.mimeType ? picture.mimeType : "";
            }
        }
        taglib_complex_property_free(pictures);
    }
    if (!artwork.empty()) {
        std::printf("  \"artwork\": {\"size\": %zu, \"mime\": %s},\n",
                    artwork.size(), json_string(mime.c_str()).c_str());
        if (argc == 3) {
            FILE *out = std::fopen(argv[2], "wb");
            if (out) {
                std::fwrite(artwork.data(), 1, artwork.size(), out);
                std::fclose(out);
            }
        }
    } else {
        std::printf("  \"artwork\": null,\n");
    }
    std::printf("  \"end\": true\n");
    std::printf("}\n");

    taglib_file_free(file);
    return 0;
}
