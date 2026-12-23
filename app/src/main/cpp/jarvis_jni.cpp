#include <jni.h>
#include <android/log.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#if JARVIS_HAS_CACTUS
#include "cactus.h"
#endif

#define TAG "JarvisJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;

#if JARVIS_HAS_CACTUS
bool g_whistle_loaded = false;
bool g_mirage_loaded = false;
bool g_needle_loaded = false;
bool g_needle_initialized = false;
std::string g_models_dir;
#endif
bool g_fallback_loaded = false;

bool file_exists(const std::string& path) {
    struct stat st {};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

std::string jstring_to_std(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

double read_rss_mb() {
    FILE* f = std::fopen("/proc/self/statm", "r");
    if (!f) return -1.0;
    long total_pages = 0;
    long rss_pages = 0;
    if (std::fscanf(f, "%ld %ld", &total_pages, &rss_pages) != 2) {
        std::fclose(f);
        return -1.0;
    }
    std::fclose(f);
    long page_size = sysconf(_SC_PAGESIZE);
    return (static_cast<double>(rss_pages) * static_cast<double>(page_size)) / (1024.0 * 1024.0);
}

std::string escape_json(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (char c : input) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out += c; break;
        }
    }
    return out;
}

std::string error_json(const char* code, const std::string& message) {
    return std::string("{\"ok\":false,\"error_code\":\"") + code +
           "\",\"message\":\"" + escape_json(message) + "\"}";
}

#if JARVIS_HAS_CACTUS
bool load_cact_file_mmap(const std::string& path, std::string& err_out) {
    int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) {
        err_out = "open() failed for " + path;
        return false;
    }
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        err_out = "empty or unreadable file: " + path;
        return false;
    }
    const size_t size = static_cast<size_t>(st.st_size);
    void* mapped = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapped == MAP_FAILED) {
        err_out = "mmap() failed for " + path;
        return false;
    }

    const int rc = cactus_load(
        static_cast<const unsigned char*>(mapped),
        static_cast<unsigned long long>(size)
    );
    munmap(mapped, size);
    if (rc != 0) {
        const char* last = cactus_last_error();
        err_out = last ? std::string(last) : "cactus_load returned non-zero";
        return false;
    }
    return true;
}

bool is_buffer_too_small(const char* err) {
    if (!err) return false;
    return std::strstr(err, "too small") != nullptr || std::strstr(err, "buffer") != nullptr;
}
#endif
} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_getEngineStatus(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    setenv("CACTUS_TELEMETRY", "0", 1);

    const double rss_mb = read_rss_mb();
    char buf[384];
#if JARVIS_HAS_CACTUS
    const int mask = cactus_models();
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"cactus_linked\":true,\"telemetry_disabled\":true,\"fallback_loaded\":%s,"
        "\"models_mask\":%d,\"rss_mb\":%.2f,\"status\":\"READY\"}",
        g_fallback_loaded ? "true" : "false",
        mask,
        rss_mb
    );
#else
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"cactus_linked\":false,\"telemetry_disabled\":true,\"fallback_loaded\":false,\"rss_mb\":%.2f,\"status\":\"ENGINE_NOT_LINKED\"}",
        rss_mb
    );
#endif
    return env->NewStringUTF(buf);
}

JNIEXPORT jdouble JNICALL
Java_com_jarvis_core_native_NativeBridge_getNativeMemoryMb(JNIEnv* /*env*/, jobject /*thiz*/) {
    return static_cast<jdouble>(read_rss_mb());
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_initModels(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring models_dir_j
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    setenv("CACTUS_TELEMETRY", "0", 1);

    const std::string dir = jstring_to_std(env, models_dir_j);
    const std::string whistle_path = dir + "/whistle.cact";
    const std::string mirage_path  = dir + "/mirage.cact";
    const std::string needle_path  = dir + "/needle3.cact";

    const bool has_whistle = file_exists(whistle_path);
    const bool has_mirage  = file_exists(mirage_path);
    const bool has_needle  = file_exists(needle_path);

#if JARVIS_HAS_CACTUS
    g_models_dir = dir;
    cactus_set_threads(4);
    std::string last_err;

    if (has_whistle && !g_whistle_loaded) {
        g_whistle_loaded = load_cact_file_mmap(whistle_path, last_err);
        if (!g_whistle_loaded) LOGW("whistle load failed: %s", last_err.c_str());
    }
    if (has_mirage && !g_mirage_loaded) {
        g_mirage_loaded = load_cact_file_mmap(mirage_path, last_err);
        if (!g_mirage_loaded) LOGW("mirage load failed: %s", last_err.c_str());
    }
    if (has_needle && !g_needle_loaded) {
        g_needle_loaded = load_cact_file_mmap(needle_path, last_err);
        if (!g_needle_loaded) LOGW("needle3 load failed: %s", last_err.c_str());
    }

    const int mask = cactus_models();
    const bool whistle_ready = g_whistle_loaded || ((mask & CACTUS_SPEECH) != 0);
    const bool mirage_ready  = g_mirage_loaded  || ((mask & CACTUS_VISION) != 0);
    const bool needle_ready  = g_needle_loaded  || ((mask & CACTUS_TEXT) != 0);
    const bool all_ok = whistle_ready && mirage_ready && needle_ready;
    const double after_rss_mb = read_rss_mb();

    LOGI("initModels dir=%s mask=%d whistle=%d mirage=%d needle=%d rss=%.2fMB",
         dir.c_str(), mask, whistle_ready, mirage_ready, needle_ready, after_rss_mb);

    char buf[640];
    if (last_err.empty()) {
        std::snprintf(
            buf,
            sizeof(buf),
            "{\"ok\":%s,\"cactus_linked\":true,\"whistle_file\":%s,\"mirage_file\":%s,\"needle_file\":%s,"
            "\"whistle_loaded\":%s,\"mirage_loaded\":%s,\"needle_loaded\":%s,\"peak_ram_mb\":%.2f}",
            all_ok ? "true" : "false",
            has_whistle ? "true" : "false",
            has_mirage ? "true" : "false",
            has_needle ? "true" : "false",
            whistle_ready ? "true" : "false",
            mirage_ready ? "true" : "false",
            needle_ready ? "true" : "false",
            after_rss_mb
        );
    } else {
        std::snprintf(
            buf,
            sizeof(buf),
            "{\"ok\":false,\"error_code\":\"LOAD_FAILED\",\"cactus_linked\":true,"
            "\"whistle_file\":%s,\"mirage_file\":%s,\"needle_file\":%s,"
            "\"whistle_loaded\":%s,\"mirage_loaded\":%s,\"needle_loaded\":%s,\"peak_ram_mb\":%.2f}",
            has_whistle ? "true" : "false",
            has_mirage ? "true" : "false",
            has_needle ? "true" : "false",
            whistle_ready ? "true" : "false",
            mirage_ready ? "true" : "false",
            needle_ready ? "true" : "false",
            after_rss_mb
        );
    }
    return env->NewStringUTF(buf);
#else
    const double rss_mb = read_rss_mb();
    char buf[512];
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"ok\":false,\"error_code\":\"ENGINE_NOT_LINKED\",\"cactus_linked\":false,"
        "\"whistle_file\":%s,\"mirage_file\":%s,\"needle_file\":%s,"
        "\"whistle_loaded\":false,\"mirage_loaded\":false,\"needle_loaded\":false,\"peak_ram_mb\":%.2f}",
        has_whistle ? "true" : "false",
        has_mirage ? "true" : "false",
        has_needle ? "true" : "false",
        rss_mb
    );
    return env->NewStringUTF(buf);
#endif
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_transcribeAudio(
    JNIEnv* env,
    jobject /*thiz*/,
    jshortArray pcm_samples,
    jint sample_rate
) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if !JARVIS_HAS_CACTUS
    (void)pcm_samples;
    (void)sample_rate;
    return env->NewStringUTF(
        error_json("ENGINE_NOT_LINKED", "libcactus.a is not linked in this build.").c_str()
    );
#else
    if ((cactus_models() & CACTUS_SPEECH) == 0) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "Import whistle.cact to enable speech transcription.").c_str()
        );
    }
    if (sample_rate != 16000) {
        return env->NewStringUTF(
            error_json("INVALID_SAMPLE_RATE", "Whistle requires 16000 Hz mono PCM.").c_str()
        );
    }
    const jsize n = env->GetArrayLength(pcm_samples);
    if (n <= 0 || n > 16000 * 30) {
        return env->NewStringUTF(
            error_json("INVALID_CLIP_LENGTH", "Clip must be between 1 and 480000 samples (<30s).").c_str()
        );
    }

    // Convert PCM-16 short samples to normalized float [-1.0, 1.0].
    std::vector<float> pcm_float(static_cast<size_t>(n));
    jshort* pcm = env->GetShortArrayElements(pcm_samples, nullptr);
    constexpr float INV_32768 = 1.0f / 32768.0f;
    for (jsize i = 0; i < n; ++i) {
        pcm_float[static_cast<size_t>(i)] = static_cast<float>(pcm[i]) * INV_32768;
    }
    env->ReleaseShortArrayElements(pcm_samples, pcm, JNI_ABORT);

    // Bias Whistle toward Lili's core English/Romanized command vocabulary.
    static const char* kCommandKeywords =
        "flashlight\ntorch\nwifi\nbluetooth\nsettings\ncamera\nscroll\nopen\nclick\nstop\nyes\nno\nhaan\nnahi\nnako\nkholo\nband\nchalu";

    std::vector<char> out(65536, 0);
    int rc = cactus_transcribe(
        pcm_float.data(),
        static_cast<int>(n),
        "en",
        kCommandKeywords,
        0,
        out.data(),
        static_cast<int>(out.size())
    );
    if (rc < 0 && is_buffer_too_small(cactus_last_error())) {
        out.assign(262144, 0);
        rc = cactus_transcribe(
            pcm_float.data(),
            static_cast<int>(n),
            "en",
            kCommandKeywords,
            0,
            out.data(),
            static_cast<int>(out.size())
        );
    }
    if (rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(
            error_json("TRANSCRIBE_FAILED", last ? last : "cactus_transcribe failed.").c_str()
        );
    }
    return env->NewStringUTF(out.data());
#endif
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_analyzeFrame(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray rgba_bytes,
    jint width,
    jint height,
    jstring query_j
) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if !JARVIS_HAS_CACTUS
    (void)rgba_bytes;
    (void)width;
    (void)height;
    (void)query_j;
    return env->NewStringUTF(
        error_json("ENGINE_NOT_LINKED", "libcactus.a is not linked in this build.").c_str()
    );
#else
    if ((cactus_models() & CACTUS_VISION) == 0) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "Import mirage.cact to enable vision analysis.").c_str()
        );
    }
    if (!rgba_bytes || width <= 0 || height <= 0) {
        return env->NewStringUTF(error_json("INVALID_FRAME", "Invalid camera frame dimensions.").c_str());
    }

    const size_t pixels = static_cast<size_t>(width) * static_cast<size_t>(height);
    const jsize len = env->GetArrayLength(rgba_bytes);
    if (static_cast<size_t>(len) < pixels * 4) {
        return env->NewStringUTF(error_json("INVALID_FRAME_SIZE", "RGBA buffer smaller than width*height*4.").c_str());
    }

    // Mirage cactus_describe() expects tightly packed RGB bytes.
    std::vector<unsigned char> rgb(pixels * 3);
    jbyte* rgba = env->GetByteArrayElements(rgba_bytes, nullptr);
    for (size_t i = 0; i < pixels; ++i) {
        rgb[i * 3 + 0] = static_cast<unsigned char>(rgba[i * 4 + 0]);
        rgb[i * 3 + 1] = static_cast<unsigned char>(rgba[i * 4 + 1]);
        rgb[i * 3 + 2] = static_cast<unsigned char>(rgba[i * 4 + 2]);
    }
    env->ReleaseByteArrayElements(rgba_bytes, rgba, JNI_ABORT);

    const std::string query = jstring_to_std(env, query_j);
    // Filter out noisy low-confidence boxes and bulky segmentation masks by default.
    // Do NOT include "description" in sections — Mirage rejects it as an unknown section name.
    static const char* kDefaultMirageOptions =
        "{\"fields\":[\"bbox\",\"score\"],"
        "\"conf\":0.20,\"text_conf\":0.35,\"max_objects\":12,\"max_text_lines\":8}";
    const char* options_ptr = (!query.empty() && query[0] == '{') ? query.c_str() : kDefaultMirageOptions;

    std::vector<char> out(65536, 0);
    int rc = cactus_describe(
        rgb.data(),
        static_cast<int>(width),
        static_cast<int>(height),
        options_ptr,
        "en",
        nullptr,
        out.data(),
        static_cast<int>(out.size())
    );
    if (rc < 0 && cactus_last_error() && std::strstr(cactus_last_error(), "invalid options") != nullptr) {
        out.assign(65536, 0);
        rc = cactus_describe(
            rgb.data(),
            static_cast<int>(width),
            static_cast<int>(height),
            nullptr,
            "en",
            nullptr,
            out.data(),
            static_cast<int>(out.size())
        );
    }
    if (rc < 0 && is_buffer_too_small(cactus_last_error())) {
        out.assign(262144, 0);
        rc = cactus_describe(
            rgb.data(),
            static_cast<int>(width),
            static_cast<int>(height),
            options_ptr,
            "en",
            nullptr,
            out.data(),
            static_cast<int>(out.size())
        );
    }
    if (rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(
            error_json("VISION_FAILED", last ? last : "cactus_describe failed.").c_str()
        );
    }
    return env->NewStringUTF(out.data());
#endif
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_routeCommand(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring transcript_j,
    jstring screen_json_j,
    jstring tools_json_j
) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if !JARVIS_HAS_CACTUS
    (void)transcript_j;
    (void)screen_json_j;
    (void)tools_json_j;
    return env->NewStringUTF(
        error_json("ENGINE_NOT_LINKED", "libcactus.a is not linked in this build.").c_str()
    );
#else
    if ((cactus_models() & CACTUS_TEXT) == 0) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "Import needle3.cact to enable tool routing.").c_str()
        );
    }
    const std::string transcript = jstring_to_std(env, transcript_j);
    const std::string screen_json = jstring_to_std(env, screen_json_j);
    const std::string tools_json = jstring_to_std(env, tools_json_j);

    // Needle 3 system turn expects environment facts (not prose instructions).
    const std::string system_facts = "device: phone; screen_nodes: " + screen_json;

    const int init_rc = cactus_init(system_facts.c_str(), tools_json.c_str(), nullptr);
    if (init_rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(
            error_json("INIT_FAILED", last ? last : "cactus_init failed for Needle 3.").c_str()
        );
    }
    g_needle_initialized = true;

    std::vector<char> out(65536, 0);
    int rc = cactus_complete(
        transcript.c_str(),
        nullptr,
        0,
        256,
        out.data(),
        static_cast<int>(out.size())
    );
    if (rc < 0 && is_buffer_too_small(cactus_last_error())) {
        out.assign(262144, 0);
        rc = cactus_complete(
            transcript.c_str(),
            nullptr,
            0,
            256,
            out.data(),
            static_cast<int>(out.size())
        );
    }
    if (rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(
            error_json("ROUTE_FAILED", last ? last : "cactus_complete failed.").c_str()
        );
    }
    return env->NewStringUTF(out.data());
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_jarvis_core_native_NativeBridge_loadFallbackModel(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring model_path_j,
    jint max_context,
    jboolean use_mmap,
    jboolean use_mlock,
    jint num_threads
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const std::string path = jstring_to_std(env, model_path_j);
    (void)max_context;
    (void)use_mmap;
    (void)use_mlock;
    if (!file_exists(path)) {
        LOGW("Fallback model missing on disk: %s", path.c_str());
        return JNI_FALSE;
    }
#if !JARVIS_HAS_CACTUS
    return JNI_FALSE;
#else
    cactus_set_threads(num_threads > 0 ? num_threads : 4);
    std::string err;
    g_fallback_loaded = load_cact_file_mmap(path, err);
    if (!g_fallback_loaded) LOGW("Fallback load failed: %s", err.c_str());
    return g_fallback_loaded ? JNI_TRUE : JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_generateFallback(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring prompt_j,
    jint max_tokens
) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if !JARVIS_HAS_CACTUS
    (void)prompt_j;
    (void)max_tokens;
    return env->NewStringUTF(
        error_json("ENGINE_NOT_LINKED", "libcactus.a is not linked in this build.").c_str()
    );
#else
    if ((cactus_models() & CACTUS_TEXT) == 0) {
        return env->NewStringUTF(
            error_json("FALLBACK_NOT_LOADED", "No text model loaded.").c_str()
        );
    }
    const std::string prompt = jstring_to_std(env, prompt_j);
    const int init_rc = cactus_init("device: phone", nullptr, nullptr);
    if (init_rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(
            error_json("FALLBACK_INIT_FAILED", last ? last : "cactus_init failed.").c_str()
        );
    }
    std::vector<char> out(65536, 0);
    const int capped = (max_tokens > 0 && max_tokens <= 512) ? max_tokens : 256;
    int rc = cactus_complete(prompt.c_str(), nullptr, 0, capped, out.data(), static_cast<int>(out.size()));
    if (rc < 0 && is_buffer_too_small(cactus_last_error())) {
        out.assign(262144, 0);
        rc = cactus_complete(prompt.c_str(), nullptr, 0, capped, out.data(), static_cast<int>(out.size()));
    }
    if (rc < 0) {
        const char* last = cactus_last_error();
        return env->NewStringUTF(error_json("FALLBACK_FAILED", last ? last : "cactus_complete failed.").c_str());
    }
    return env->NewStringUTF(out.data());
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_jarvis_core_native_NativeBridge_unloadFallbackModel(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const bool was_fallback_loaded = g_fallback_loaded;
#if JARVIS_HAS_CACTUS
    cactus_reset();
    g_fallback_loaded = false;
    g_needle_initialized = false;

    if (!g_models_dir.empty()) {
        const int mask = cactus_models();
        std::string err;

        const std::string whistle_path = g_models_dir + "/whistle.cact";
        if ((mask & CACTUS_SPEECH) == 0 && file_exists(whistle_path)) {
            g_whistle_loaded = load_cact_file_mmap(whistle_path, err);
            if (!g_whistle_loaded) LOGW("whistle reload after reset failed: %s", err.c_str());
        } else {
            g_whistle_loaded = ((mask & CACTUS_SPEECH) != 0);
        }

        const std::string mirage_path = g_models_dir + "/mirage.cact";
        if ((mask & CACTUS_VISION) == 0 && file_exists(mirage_path)) {
            g_mirage_loaded = load_cact_file_mmap(mirage_path, err);
            if (!g_mirage_loaded) LOGW("mirage reload after reset failed: %s", err.c_str());
        } else {
            g_mirage_loaded = ((mask & CACTUS_VISION) != 0);
        }

        const std::string needle_path = g_models_dir + "/needle3.cact";
        if ((was_fallback_loaded || (mask & CACTUS_TEXT) == 0) && file_exists(needle_path)) {
            g_needle_loaded = load_cact_file_mmap(needle_path, err);
            if (!g_needle_loaded) LOGW("needle3 reload after reset failed: %s", err.c_str());
        } else {
            g_needle_loaded = ((mask & CACTUS_TEXT) != 0);
        }
    }
#else
    (void)was_fallback_loaded;
    g_fallback_loaded = false;
#endif
    return JNI_TRUE;
}

} // extern "C"
