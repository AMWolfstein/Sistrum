/*
 * JNI bridge for the pinned NativeTagLib shim.
 *
 * One call opens the file once, reads every text property, the audio
 * properties, and the first embedded picture. The payload comes back as UTF-8
 * bytes so Kotlin decodes it without JNI's modified-UTF-8 limits.
 *
 * Pictures are selected and size-checked through TagLib's C++ variant API
 * before the payload is copied into the bridge. The C binding's
 * taglib_complex_property_get would malloc and memcpy every picture in the
 * file, so an album with several large covers could exceed the 32 MiB cap many
 * times before the first picture was even inspected.
 */
#include <jni.h>

#include <fcntl.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <exception>
#include <limits>
#include <map>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include <aifffile.h>
#include <apefile.h>
#include <dsdifffile.h>
#include <dsffile.h>
#include <fileref.h>
#include <flacfile.h>
#include <mp4file.h>
#include <mpegfile.h>
#include <opusfile.h>
#include <tbytevector.h>
#include <tfilestream.h>
#include <tstring.h>
#include <tvariant.h>
#include <vorbisfile.h>
#include <wavfile.h>
#include <wavpackfile.h>

#include "NativeTagLib.h"
#include "descriptor_path.h"

namespace {

constexpr std::size_t kMaxArtworkBytes = 32u * 1024u * 1024u;

std::string jsonString(const char *value) {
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

void throwJava(JNIEnv *env, const char *className, const char *message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass(className);
    if (type) env->ThrowNew(type, message);
}

void throwIo(JNIEnv *env, const char *message) {
    throwJava(env, "java/io/IOException", message);
}

jbyteArray bytes(JNIEnv *env, const void *data, std::size_t size) {
    if (size > static_cast<std::size_t>(std::numeric_limits<jsize>::max())) {
        throwIo(env, "The tag payload is too large for a Java array");
        return nullptr;
    }
    jbyteArray array = env->NewByteArray(static_cast<jsize>(size));
    if (!array) return nullptr;
    env->SetByteArrayRegion(
        array, 0, static_cast<jsize>(size), static_cast<const jbyte *>(data));
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(array);
        return nullptr;
    }
    return array;
}

/** Owns the opaque C handle so every early return frees the TagLib file. */
struct TagLibFile {
    // Set only for a descriptor path. TagLib does not own the stream, so it
    // outlives the file and is destroyed after it.
    std::unique_ptr<TagLib::FileStream> stream;
    TagLib_File *value = nullptr;
    ~TagLibFile() {
        if (value) taglib_file_free(value);
    }
};

/** Owns a `char **` array returned by the C binding. */
struct PropertyArray {
    char **value = nullptr;
    explicit PropertyArray(char **array) : value(array) {}
    ~PropertyArray() {
        if (value) taglib_property_free(value);
    }
};

/** The stream counterpart of taglib_file_new_type() for the types Kotlin sends. */
TagLib_File *openStream(TagLib::IOStream *stream, jint fileType) {
    TagLib::File *file = nullptr;
    switch (fileType) {
        case TagLib_File_MPEG: file = new TagLib::MPEG::File(stream); break;
        case TagLib_File_OggVorbis: file = new TagLib::Ogg::Vorbis::File(stream); break;
        case TagLib_File_FLAC: file = new TagLib::FLAC::File(stream); break;
        case TagLib_File_WavPack: file = new TagLib::WavPack::File(stream); break;
        case TagLib_File_MP4: file = new TagLib::MP4::File(stream); break;
        case TagLib_File_AIFF: file = new TagLib::RIFF::AIFF::File(stream); break;
        case TagLib_File_WAV: file = new TagLib::RIFF::WAV::File(stream); break;
        case TagLib_File_APE: file = new TagLib::APE::File(stream); break;
        case TagLib_File_Opus: file = new TagLib::Ogg::Opus::File(stream); break;
        case TagLib_File_DSF: file = new TagLib::DSF::File(stream); break;
        case TagLib_File_DSDIFF: file = new TagLib::DSDIFF::File(stream); break;
        default: break;
    }
    // A negative type means content detection, as taglib_file_new does.
    if (!file && fileType >= 0) return nullptr;
    return reinterpret_cast<TagLib_File *>(
        file ? new TagLib::FileRef(file) : new TagLib::FileRef(stream));
}

void openTagLib(TagLibFile &file, const char *path, jint fileType, bool writable) {
    const int descriptor = airmedy_descriptor_of(path);
    if (descriptor < 0) {
        file.value = fileType >= 0
            ? taglib_file_new_type(path, static_cast<TagLib_File_Type>(fileType))
            : taglib_file_new(path);
        return;
    }
    // Never reopen the path (see descriptor_path.h). The stream closes this duplicate.
    const int duplicate = fcntl(descriptor, F_DUPFD_CLOEXEC, 0);
    if (duplicate < 0) return;
    if (lseek(duplicate, 0, SEEK_SET) < 0) {
        close(duplicate);
        return;
    }
    file.stream = std::make_unique<TagLib::FileStream>(duplicate, !writable);
    if (!file.stream->isOpen()) {
        close(duplicate);
        return;
    }
    file.value = openStream(file.stream.get(), fileType);
}

jobjectArray readTags(JNIEnv *env, jbyteArray pathBytes, jint fileType) {
    if (!pathBytes) {
        throwIo(env, "A file path is required");
        return nullptr;
    }
    const jsize pathLength = env->GetArrayLength(pathBytes);
    std::vector<char> path(static_cast<std::size_t>(pathLength) + 1);
    env->GetByteArrayRegion(pathBytes, 0, pathLength, reinterpret_cast<jbyte *>(path.data()));
    if (env->ExceptionCheck()) return nullptr;
    path[static_cast<std::size_t>(pathLength)] = '\0';

    TagLibFile file;
    // A SAF descriptor is exposed as /proc/self/fd/N and has no extension.
    // The caller supplies the pinned extension's TagLib type so every format,
    // including the content-detection gap for DSDIFF, opens explicitly.
    openTagLib(file, path.data(), fileType, false);
    if (!file.value) {
        throwIo(env, "TagLib cannot open the audio file");
        return nullptr;
    }
    TagLib_AudioProperties *audio =
        const_cast<TagLib_AudioProperties *>(taglib_file_audioproperties(file.value));
    if (taglib_file_is_valid(file.value) == 0 || !audio) {
        throwIo(env, "The audio file is not valid or has no audio properties");
        return nullptr;
    }

    std::map<std::string, std::vector<std::string>> properties;
    if (char **keys = taglib_property_keys(file.value)) {
        PropertyArray ownedKeys(keys);
        for (int index = 0; ownedKeys.value[index]; ++index) {
            std::vector<std::string> values;
            if (char **list = taglib_property_get(file.value, ownedKeys.value[index])) {
                PropertyArray ownedValues(list);
                for (int offset = 0; ownedValues.value[offset]; ++offset) {
                    values.emplace_back(ownedValues.value[offset]);
                }
            }
            properties[ownedKeys.value[index]] = std::move(values);
        }
    }

    std::string json = "{\"properties\":{";
    bool firstKey = true;
    for (const auto &entry : properties) {
        if (!firstKey) json += ",";
        firstKey = false;
        json += jsonString(entry.first.c_str());
        json += ":[";
        for (std::size_t index = 0; index < entry.second.size(); ++index) {
            if (index) json += ",";
            json += jsonString(entry.second[index].c_str());
        }
        json += "]";
    }
    json += "},\"audio\":{";
    json += "\"duration\":" + std::to_string(taglib_audioproperties_length(audio));
    json += ",\"bitrate\":" + std::to_string(taglib_audioproperties_bitrate(audio));
    json += ",\"sampleRate\":" + std::to_string(taglib_audioproperties_samplerate(audio));
    json += ",\"bitDepth\":" + std::to_string(airmedy_bit_depth(audio));
    json += ",\"codec\":" + jsonString(airmedy_codec(audio));
    json += "}}";

    std::vector<unsigned char> artwork;
    std::string mime;
    // The C handle is a TagLib::FileRef (that is what taglib_file_new returns).
    // complexProperties() keeps picture payloads implicitly shared, unlike the
    // C binding which copies every payload. Select the first picture and check
    // its size before making the one copy this bridge needs.
    const auto *reference = reinterpret_cast<const TagLib::FileRef *>(file.value);
    const TagLib::List<TagLib::VariantMap> pictures = reference->complexProperties("PICTURE");
    if (!pictures.isEmpty()) {
        const TagLib::VariantMap &first = pictures.front();
        const TagLib::Variant data = first.value("data");
        if (data.type() == TagLib::Variant::ByteVector) {
            const TagLib::ByteVector image = data.value<TagLib::ByteVector>();
            if (image.size() > 0 && image.size() <= kMaxArtworkBytes) {
                artwork.assign(image.data(), image.data() + image.size());
                const TagLib::Variant type = first.value("mimeType");
                if (type.type() == TagLib::Variant::String) {
                    mime = type.value<TagLib::String>().to8Bit(true);
                }
            }
        }
    }

    jclass objectClass = env->FindClass("java/lang/Object");
    if (!objectClass) return nullptr;
    jobjectArray result = env->NewObjectArray(3, objectClass, nullptr);
    if (!result) return nullptr;

    jbyteArray jsonBytes = bytes(env, json.data(), json.size());
    if (!jsonBytes) return nullptr;
    env->SetObjectArrayElement(result, 0, jsonBytes);
    env->DeleteLocalRef(jsonBytes);
    if (env->ExceptionCheck()) return nullptr;

    if (!artwork.empty()) {
        jbyteArray artworkBytes = bytes(env, artwork.data(), artwork.size());
        if (!artworkBytes) return nullptr;
        env->SetObjectArrayElement(result, 1, artworkBytes);
        env->DeleteLocalRef(artworkBytes);
        if (env->ExceptionCheck()) return nullptr;
        jbyteArray mimeBytes = bytes(env, mime.data(), mime.size());
        if (!mimeBytes) return nullptr;
        env->SetObjectArrayElement(result, 2, mimeBytes);
        env->DeleteLocalRef(mimeBytes);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

bool openTagFile(TagLibFile &file, JNIEnv *env, jbyteArray pathBytes, jint fileType) {
    if (!pathBytes) {
        throwIo(env, "A file path is required");
        return false;
    }
    const jsize pathLength = env->GetArrayLength(pathBytes);
    std::vector<char> path(static_cast<std::size_t>(pathLength) + 1);
    env->GetByteArrayRegion(pathBytes, 0, pathLength, reinterpret_cast<jbyte *>(path.data()));
    if (env->ExceptionCheck()) return false;
    path[static_cast<std::size_t>(pathLength)] = '\0';
    openTagLib(file, path.data(), fileType, true);
    if (!file.value) {
        throwIo(env, "TagLib cannot open the audio file");
        return false;
    }
    if (taglib_file_is_valid(file.value) == 0) {
        throwIo(env, "The audio file is not valid");
        return false;
    }
    return true;
}

std::string javaString(JNIEnv *env, jstring value) {
    if (!value) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::string javaBytes(JNIEnv *env, jbyteArray value) {
    if (!value) return {};
    const jsize size = env->GetArrayLength(value);
    std::string result(static_cast<std::size_t>(size), '\0');
    if (size > 0) {
        env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte *>(&result[0]));
    }
    return result;
}

jboolean writeTags(
    JNIEnv *env,
    jbyteArray pathBytes,
    jint fileType,
    jobjectArray keys,
    jobjectArray values,
    jbyteArray artworkBytes,
    jstring mimeValue,
    jboolean removeArtwork) {
    if (!keys || !values) {
        throwIo(env, "Tag keys and values are required");
        return JNI_FALSE;
    }
    const jsize count = env->GetArrayLength(keys);
    if (env->GetArrayLength(values) != count) {
        throwIo(env, "Tag keys and values must have the same length");
        return JNI_FALSE;
    }
    TagLibFile file;
    if (!openTagFile(file, env, pathBytes, fileType)) return JNI_FALSE;
    for (jsize index = 0; index < count; ++index) {
        auto key = static_cast<jbyteArray>(env->GetObjectArrayElement(keys, index));
        auto value = static_cast<jbyteArray>(env->GetObjectArrayElement(values, index));
        if (env->ExceptionCheck()) return JNI_FALSE;
        const std::string keyText = javaBytes(env, key);
        const std::string valueText = javaBytes(env, value);
        if (key) env->DeleteLocalRef(key);
        if (value) env->DeleteLocalRef(value);
        if (keyText.empty()) {
            throwIo(env, "A tag key must not be empty");
            return JNI_FALSE;
        }
        taglib_property_set(
            file.value, keyText.c_str(), valueText.empty() ? nullptr : valueText.c_str());
    }
    if (removeArtwork) {
        if (!taglib_complex_property_set(file.value, "PICTURE", nullptr)) {
            throwIo(env, "TagLib could not remove the embedded picture");
            return JNI_FALSE;
        }
    } else if (artworkBytes) {
        const jsize size = env->GetArrayLength(artworkBytes);
        std::vector<char> artwork(static_cast<std::size_t>(size));
        env->GetByteArrayRegion(
            artworkBytes, 0, size, reinterpret_cast<jbyte *>(artwork.data()));
        if (env->ExceptionCheck()) return JNI_FALSE;
        if (size <= 0) {
            throwIo(env, "Artwork data is empty");
            return JNI_FALSE;
        }
        const std::string mime = javaString(env, mimeValue);
        if (airmedy_set_picture(
                file.value, artwork.data(), static_cast<unsigned int>(size),
                mime.empty() ? "image/jpeg" : mime.c_str()) == 0) {
            throwIo(env, "TagLib could not replace the embedded picture");
            return JNI_FALSE;
        }
    }
    if (taglib_file_save(file.value) == 0) {
        throwIo(env, "TagLib could not save the tags");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_amwolfstein_sistrum_library_metadata_NativeTagLib_nativeRead(
    JNIEnv *env, jobject /* receiver */, jbyteArray pathBytes) {
    try {
        return readTags(env, pathBytes, -1);
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to read the tags");
    } catch (const std::exception &error) {
        throwIo(env, error.what());
    } catch (...) {
        throwIo(env, "Unknown native tag reader failure");
    }
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_amwolfstein_sistrum_library_metadata_NativeTagLib_nativeReadTyped(
    JNIEnv *env, jobject /* receiver */, jbyteArray pathBytes, jint fileType) {
    try {
        return readTags(env, pathBytes, fileType);
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to read the tags");
    } catch (const std::exception &error) {
        throwIo(env, error.what());
    } catch (...) {
        throwIo(env, "Unknown native tag reader failure");
    }
    return nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_amwolfstein_sistrum_library_metadata_NativeTagLib_nativeWrite(
    JNIEnv *env, jobject /* receiver */, jbyteArray pathBytes, jint fileType,
    jobjectArray keys, jobjectArray values, jbyteArray artworkBytes,
    jstring mimeValue, jboolean removeArtwork) {
    try {
        return writeTags(env, pathBytes, fileType, keys, values, artworkBytes, mimeValue, removeArtwork);
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to write the tags");
    } catch (const std::exception &error) {
        throwIo(env, error.what());
    } catch (...) {
        throwIo(env, "Unknown native tag writer failure");
    }
    return JNI_FALSE;
}
