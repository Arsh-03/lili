#include <jni.h>
#include <android/log.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

#if JARVIS_HAS_CACTUS
#include "cactus.h"
#endif

#define TAG "JarvisJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;

#if JARVIS_HAS_CACTUS
cactus_model_t g_whistle = nullptr;
cactus_model_t g_mirage = nullptr;
cactus_model_t g_needle = nullptr;
cactus_model_t g_fallback = nullptr;
#endif
bool g_fallback_loaded = false;
int g_fallback_max_ctx = 0;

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
} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_jarvis_core_native_NativeBridge_getEngineStatus(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    setenv("CACTUS_TELEMETRY", "0", 1);

    const double rss_mb = read_rss_mb();
    char buf[320];
#if JARVIS_HAS_CACTUS
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"cactus_linked\":true,\"telemetry_disabled\":true,\"fallback_loaded\":%s,\"rss_mb\":%.2f,\"status\":\"READY\"}",
        g_fallback_loaded ? "true" : "false",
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
    const bool has_whistle = file_exists(dir + "/whistle.cact");
    const bool has_mirage  = file_exists(dir + "/mirage.cact");
    const bool has_needle  = file_exists(dir + "/needle3.cact");
    const double rss_mb = read_rss_mb();

    char buf[512];
#if JARVIS_HAS_CACTUS
    bool whistle_ok = false;
    bool mirage_ok = false;
    bool needle_ok = false;

    if (has_whistle && !g_whistle) {
        g_whistle = cactus_init((dir + "/whistle.cact").c_str(), nullptr, false);
        whistle_ok = (g_whistle != nullptr);
    } else {
        whistle_ok = (g_whistle != nullptr);
    }

    if (has_mirage && !g_mirage) {
        g_mirage = cactus_init((dir + "/mirage.cact").c_str(), nullptr, false);
        mirage_ok = (g_mirage != nullptr);
    } else {
        mirage_ok = (g_mirage != nullptr);
    }

    if (has_needle && !g_needle) {
        g_needle = cactus_init((dir + "/needle3.cact").c_str(), nullptr, false);
        needle_ok = (g_needle != nullptr);
    } else {
        needle_ok = (g_needle != nullptr);
    }

    const bool all_ok = whistle_ok && mirage_ok && needle_ok;
    const double after_rss_mb = read_rss_mb();
    LOGI("initModels done: whistle=%d mirage=%d needle=%d rss=%.2fMB",
         whistle_ok, mirage_ok, needle_ok, after_rss_mb);

    std::snprintf(
        buf,
        sizeof(buf),
        "{\"ok\":%s,\"cactus_linked\":true,\"whistle_file\":%s,\"mirage_file\":%s,\"needle_file\":%s,"
        "\"whistle_loaded\":%s,\"mirage_loaded\":%s,\"needle_loaded\":%s,\"peak_ram_mb\":%.2f}",
        all_ok ? "true" : "false",
        has_whistle ? "true" : "false",
        has_mirage ? "true" : "false",
        has_needle ? "true" : "false",
        whistle_ok ? "true" : "false",
        mirage_ok ? "true" : "false",
        needle_ok ? "true" : "false",
        after_rss_mb
    );
#else
    LOGW("initModels called while Cactus SDK is not linked. Reporting real file presence only.");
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
#endif
    return env->NewStringUTF(buf);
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
    if (!g_whistle) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "whistle.cact is not loaded.").c_str()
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
    jshort* pcm = env->GetShortArrayElements(pcm_samples, nullptr);
    char response[4096];
    std::memset(response, 0, sizeof(response));
    cactus_complete(
        g_whistle,
        "[{\"role\":\"user\",\"content\":\"Transcribe audio\"}]",
        response,
        sizeof(response),
        "{\"max_tokens\":256}",
        nullptr,
        nullptr,
        nullptr,
        reinterpret_cast<const float*>(pcm),
        static_cast<size_t>(n)
    );
    env->ReleaseShortArrayElements(pcm_samples, pcm, JNI_ABORT);
    return env->NewStringUTF(response);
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
    if (!g_mirage) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "mirage.cact is not loaded.").c_str()
        );
    }
    const std::string query = jstring_to_std(env, query_j);
    (void)rgba_bytes;
    (void)width;
    (void)height;
    (void)query;
    return env->NewStringUTF(
        error_json("VISION_BINDING_PENDING", "Connect exact cactus.h vision buffer API once header is staged.").c_str()
    );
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
    if (!g_needle) {
        return env->NewStringUTF(
            error_json("MODEL_NOT_LOADED", "needle3.cact is not loaded.").c_str()
        );
    }
    const std::string transcript = jstring_to_std(env, transcript_j);
    const std::string screen_json = jstring_to_std(env, screen_json_j);
    const std::string tools_json = jstring_to_std(env, tools_json_j);

    const std::string messages =
        "[{\"role\":\"system\",\"content\":\"Screen:" + escape_json(screen_json) +
        "\"},{\"role\":\"user\",\"content\":\"" + escape_json(transcript) + "\"}]";

    char response[4096];
    std::memset(response, 0, sizeof(response));
    cactus_complete(
        g_needle,
        messages.c_str(),
        response,
        sizeof(response),
        "{\"max_tokens\":256}",
        tools_json.c_str(),
        nullptr,
        nullptr,
        nullptr,
        0
    );
    return env->NewStringUTF(response);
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
    (void)use_mmap;
    (void)use_mlock;
    (void)num_threads;

    if (!file_exists(path)) {
        LOGW("Fallback model missing on disk: %s", path.c_str());
        return JNI_FALSE;
    }
#if !JARVIS_HAS_CACTUS
    LOGW("Cannot load fallback model: libcactus.a not linked.");
    return JNI_FALSE;
#else
    if (g_fallback) {
        g_fallback_loaded = true;
        return JNI_TRUE;
    }
    g_fallback = cactus_init(path.c_str(), nullptr, false);
    g_fallback_loaded = (g_fallback != nullptr);
    g_fallback_max_ctx = (max_context > 0 && max_context <= 2048) ? max_context : 2048;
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
    if (!g_fallback || !g_fallback_loaded) {
        return env->NewStringUTF(
            error_json("FALLBACK_NOT_LOADED", "Fallback int4 model is not currently loaded.").c_str()
        );
    }
    const std::string prompt = jstring_to_std(env, prompt_j);
    const std::string messages = "[{\"role\":\"user\",\"content\":\"" + escape_json(prompt) + "\"}]";
    char opts[128];
    const int capped = (max_tokens > 0 && max_tokens <= 512) ? max_tokens : 256;
    std::snprintf(opts, sizeof(opts), "{\"max_tokens\":%d,\"max_context\":%d}", capped, g_fallback_max_ctx);

    char response[4096];
    std::memset(response, 0, sizeof(response));
    cactus_complete(g_fallback, messages.c_str(), response, sizeof(response), opts, nullptr, nullptr, nullptr, nullptr, 0);
    return env->NewStringUTF(response);
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_jarvis_core_native_NativeBridge_unloadFallbackModel(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if JARVIS_HAS_CACTUS
    if (g_fallback) {
        // Release handle once exact cactus_free/cactus_destroy signature is confirmed in staged cactus.h.
        g_fallback = nullptr;
    }
#endif
    g_fallback_loaded = false;
    g_fallback_max_ctx = 0;
    return JNI_TRUE;
}

} // extern "C"
