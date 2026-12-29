#include <jni.h>
#include <mpv/client.h>

#include <android/log.h>

#include <cstdint>
#include <string>
#include <vector>

extern "C" int av_jni_set_java_vm(void* vm, void* log_ctx);

namespace {

constexpr const char* kLogTag = "YanamixMpv";
constexpr int kDataNone = 0;
constexpr int kDataProperty = 1;
constexpr int kDataEndFile = 2;
constexpr int kDataLogMessage = 3;

mpv_handle* handle_from(jlong value) {
    return reinterpret_cast<mpv_handle*>(static_cast<intptr_t>(value));
}

jlong handle_to(mpv_handle* handle) {
    return static_cast<jlong>(reinterpret_cast<intptr_t>(handle));
}

jstring string_or_null(JNIEnv* env, const char* value) {
    return value == nullptr ? nullptr : env->NewStringUTF(value);
}

std::string to_string(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result = chars != nullptr ? chars : "";
    if (chars != nullptr) {
        env->ReleaseStringUTFChars(value, chars);
    }
    return result;
}

jobject new_event(
    JNIEnv* env,
    int event_id,
    int error,
    uint64_t reply_userdata,
    int data_type = kDataNone,
    const char* property_name = nullptr,
    int property_format = MPV_FORMAT_NONE,
    const char* string_value = nullptr,
    double double_value = 0.0,
    int64_t long_value = 0,
    bool boolean_value = false,
    int end_file_reason = 0,
    const char* log_prefix = nullptr,
    const char* log_level = nullptr,
    const char* log_text = nullptr,
    int log_level_value = 0
) {
    jclass event_class = env->FindClass("me/paxton/yanamix/videoplayer/backend/mpv/AndroidMpvNativeEvent");
    if (event_class == nullptr) {
        return nullptr;
    }
    jmethodID constructor = env->GetMethodID(
        event_class,
        "<init>",
        "(IIJILjava/lang/String;ILjava/lang/String;DJZILjava/lang/String;Ljava/lang/String;Ljava/lang/String;I)V"
    );
    if (constructor == nullptr) {
        return nullptr;
    }
    jstring property_name_string = string_or_null(env, property_name);
    jstring string_value_string = string_or_null(env, string_value);
    jstring log_prefix_string = string_or_null(env, log_prefix);
    jstring log_level_string = string_or_null(env, log_level);
    jstring log_text_string = string_or_null(env, log_text);
    jobject event = env->NewObject(
        event_class,
        constructor,
        static_cast<jint>(event_id),
        static_cast<jint>(error),
        static_cast<jlong>(reply_userdata),
        static_cast<jint>(data_type),
        property_name_string,
        static_cast<jint>(property_format),
        string_value_string,
        static_cast<jdouble>(double_value),
        static_cast<jlong>(long_value),
        static_cast<jboolean>(boolean_value),
        static_cast<jint>(end_file_reason),
        log_prefix_string,
        log_level_string,
        log_text_string,
        static_cast<jint>(log_level_value)
    );
    if (property_name_string != nullptr) env->DeleteLocalRef(property_name_string);
    if (string_value_string != nullptr) env->DeleteLocalRef(string_value_string);
    if (log_prefix_string != nullptr) env->DeleteLocalRef(log_prefix_string);
    if (log_level_string != nullptr) env->DeleteLocalRef(log_level_string);
    if (log_text_string != nullptr) env->DeleteLocalRef(log_text_string);
    return event;
}

jobject property_event(JNIEnv* env, mpv_event* event) {
    auto* property = static_cast<mpv_event_property*>(event->data);
    if (property == nullptr || property->name == nullptr) {
        return new_event(env, event->event_id, event->error, event->reply_userdata);
    }
    const char* string_value = nullptr;
    double double_value = 0.0;
    int64_t long_value = 0;
    bool boolean_value = false;
    if (property->data != nullptr) {
        switch (property->format) {
            case MPV_FORMAT_STRING: {
                string_value = *static_cast<char**>(property->data);
                break;
            }
            case MPV_FORMAT_DOUBLE: {
                double_value = *static_cast<double*>(property->data);
                break;
            }
            case MPV_FORMAT_INT64: {
                long_value = *static_cast<int64_t*>(property->data);
                break;
            }
            case MPV_FORMAT_FLAG: {
                boolean_value = *static_cast<int*>(property->data) != 0;
                break;
            }
            default:
                break;
        }
    }
    return new_event(
        env,
        event->event_id,
        event->error,
        event->reply_userdata,
        kDataProperty,
        property->name,
        property->data == nullptr ? MPV_FORMAT_NONE : property->format,
        string_value,
        double_value,
        long_value,
        boolean_value
    );
}

jobject end_file_event(JNIEnv* env, mpv_event* event) {
    auto* end_file = static_cast<mpv_event_end_file*>(event->data);
    return new_event(
        env,
        event->event_id,
        end_file != nullptr ? end_file->error : event->error,
        event->reply_userdata,
        kDataEndFile,
        nullptr,
        MPV_FORMAT_NONE,
        nullptr,
        0.0,
        0,
        false,
        end_file != nullptr ? end_file->reason : 0
    );
}

jobject log_message_event(JNIEnv* env, mpv_event* event) {
    auto* message = static_cast<mpv_event_log_message*>(event->data);
    return new_event(
        env,
        event->event_id,
        event->error,
        event->reply_userdata,
        kDataLogMessage,
        nullptr,
        MPV_FORMAT_NONE,
        nullptr,
        0.0,
        0,
        false,
        0,
        message != nullptr ? message->prefix : nullptr,
        message != nullptr ? message->level : nullptr,
        message != nullptr ? message->text : nullptr,
        message != nullptr ? message->log_level : 0
    );
}

std::vector<std::string> to_string_vector(JNIEnv* env, jobjectArray values) {
    std::vector<std::string> result;
    if (values == nullptr) {
        return result;
    }
    const jsize size = env->GetArrayLength(values);
    result.reserve(static_cast<size_t>(size));
    for (jsize index = 0; index < size; index++) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(values, index));
        result.push_back(to_string(env, value));
        if (value != nullptr) {
            env->DeleteLocalRef(value);
        }
    }
    return result;
}

std::vector<const char*> to_mpv_args(const std::vector<std::string>& values) {
    std::vector<const char*> result;
    result.reserve(values.size() + 1);
    for (const std::string& value : values) {
        result.push_back(value.c_str());
    }
    result.push_back(nullptr);
    return result;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    const int code = av_jni_set_java_vm(reinterpret_cast<void*>(vm), nullptr);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "av_jni_set_java_vm=%d", code);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_create(JNIEnv*, jobject) {
    return handle_to(mpv_create());
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_initialize(JNIEnv*, jobject, jlong handle) {
    return mpv_initialize(handle_from(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_terminateDestroy(JNIEnv*, jobject, jlong handle) {
    mpv_terminate_destroy(handle_from(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_setOptionString(
    JNIEnv* env,
    jobject,
    jlong handle,
    jstring name,
    jstring value
) {
    const std::string name_value = to_string(env, name);
    const std::string option_value = to_string(env, value);
    return mpv_set_option_string(handle_from(handle), name_value.c_str(), option_value.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_setOptionInt64(
    JNIEnv* env,
    jobject,
    jlong handle,
    jstring name,
    jlong value
) {
    const std::string name_value = to_string(env, name);
    int64_t option_value = static_cast<int64_t>(value);
    return mpv_set_option(handle_from(handle), name_value.c_str(), MPV_FORMAT_INT64, &option_value);
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_setPropertyString(
    JNIEnv* env,
    jobject,
    jlong handle,
    jstring name,
    jstring value
) {
    const std::string name_value = to_string(env, name);
    const std::string property_value = to_string(env, value);
    return mpv_set_property_string(handle_from(handle), name_value.c_str(), property_value.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_getPropertyString(
    JNIEnv* env,
    jobject,
    jlong handle,
    jstring name
) {
    const std::string name_value = to_string(env, name);
    // mpv_get_property_string 返回的缓冲区归调用方所有，必须经 mpv_free 释放，否则每次采样泄漏。
    char* value = mpv_get_property_string(handle_from(handle), name_value.c_str());
    if (value == nullptr) {
        return nullptr;
    }
    jstring result = env->NewStringUTF(value);
    mpv_free(value);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_command(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobjectArray args
) {
    const std::vector<std::string> values = to_string_vector(env, args);
    const std::vector<const char*> mpv_args = to_mpv_args(values);
    return mpv_command(handle_from(handle), const_cast<const char**>(mpv_args.data()));
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_commandAsync(
    JNIEnv* env,
    jobject,
    jlong handle,
    jlong reply_userdata,
    jobjectArray args
) {
    const std::vector<std::string> values = to_string_vector(env, args);
    const std::vector<const char*> mpv_args = to_mpv_args(values);
    return mpv_command_async(
        handle_from(handle),
        static_cast<uint64_t>(reply_userdata),
        const_cast<const char**>(mpv_args.data())
    );
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_observeProperty(
    JNIEnv* env,
    jobject,
    jlong handle,
    jlong reply_userdata,
    jstring name,
    jint format
) {
    const std::string name_value = to_string(env, name);
    return mpv_observe_property(
        handle_from(handle),
        static_cast<uint64_t>(reply_userdata),
        name_value.c_str(),
        static_cast<mpv_format>(format)
    );
}

extern "C" JNIEXPORT jint JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_requestLogMessages(
    JNIEnv* env,
    jobject,
    jlong handle,
    jstring min_level
) {
    const std::string min_level_value = to_string(env, min_level);
    return mpv_request_log_messages(handle_from(handle), min_level_value.c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_bindAndroidSurface(
    JNIEnv* env,
    jobject,
    jlong handle,
    jobject surface
) {
    jobject surface_ref = env->NewGlobalRef(surface);
    if (surface_ref == nullptr) {
        return MPV_ERROR_INVALID_PARAMETER;
    }
    int64_t wid = reinterpret_cast<int64_t>(surface_ref);
    const int code = mpv_set_option(handle_from(handle), "wid", MPV_FORMAT_INT64, &wid);
    if (code < 0) {
        env->DeleteGlobalRef(surface_ref);
        return code;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(surface_ref));
}

extern "C" JNIEXPORT void JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_deleteSurfaceRef(
    JNIEnv* env,
    jobject,
    jlong surface_ref
) {
    if (surface_ref != 0) {
        env->DeleteGlobalRef(reinterpret_cast<jobject>(static_cast<intptr_t>(surface_ref)));
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_waitEvent(JNIEnv* env, jobject, jlong handle) {
    mpv_event* event = mpv_wait_event(handle_from(handle), -1);
    if (event == nullptr) {
        return nullptr;
    }
    switch (event->event_id) {
        case MPV_EVENT_PROPERTY_CHANGE:
            return property_event(env, event);
        case MPV_EVENT_END_FILE:
            return end_file_event(env, event);
        case MPV_EVENT_LOG_MESSAGE:
            return log_message_event(env, event);
        default:
            return new_event(env, event->event_id, event->error, event->reply_userdata);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_wakeup(JNIEnv*, jobject, jlong handle) {
    mpv_wakeup(handle_from(handle));
}

extern "C" JNIEXPORT jstring JNICALL
Java_me_paxton_yanamix_videoplayer_backend_mpv_AndroidMpvNativeBridge_errorString(JNIEnv* env, jobject, jint code) {
    const char* message = mpv_error_string(code);
    return env->NewStringUTF(message != nullptr ? message : "unknown mpv error");
}
