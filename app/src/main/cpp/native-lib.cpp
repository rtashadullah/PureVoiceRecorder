#include "AudioEngine.h"

#include <jni.h>
#include <android/log.h>
#include <memory>
#include <mutex>
#include <string>

#define LOG_TAG "PureVoiceJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
std::unique_ptr<AudioEngine> gEngine;
std::mutex gEngineMutex;

AudioEngine* getEngine() {
    std::lock_guard<std::mutex> lock(gEngineMutex);
    if (!gEngine) {
        gEngine = std::make_unique<AudioEngine>();
    }
    return gEngine.get();
}
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeStart(
        JNIEnv* env, jobject /*thiz*/, jint usbDeviceId, jstring outputPath) {
    AudioEngine* engine = getEngine();
    if (!engine) return JNI_FALSE;

    const char* pathChars = env->GetStringUTFChars(outputPath, nullptr);
    if (!pathChars) return JNI_FALSE;
    std::string path(pathChars);
    env->ReleaseStringUTFChars(outputPath, pathChars);

    const bool ok = engine->start(static_cast<int32_t>(usbDeviceId), path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeStop(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    if (engine) {
        engine->stop();
    }
}

JNIEXPORT jboolean JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeIsRunning(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    return (engine && engine->isRunning()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeSetNoiseSuppressionEnabled(
        JNIEnv* /*env*/, jobject /*thiz*/, jboolean enabled) {
    AudioEngine* engine = getEngine();
    if (engine) engine->setNoiseSuppressionEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeSetSpeakerLockEnabled(
        JNIEnv* /*env*/, jobject /*thiz*/, jboolean enabled) {
    AudioEngine* engine = getEngine();
    if (engine) engine->setSpeakerLockEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeSetTargetSimilarity(
        JNIEnv* /*env*/, jobject /*thiz*/, jfloat similarity) {
    AudioEngine* engine = getEngine();
    if (engine) engine->setTargetSimilarity(similarity);
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeSetSimilarityThreshold(
        JNIEnv* /*env*/, jobject /*thiz*/, jfloat threshold) {
    AudioEngine* engine = getEngine();
    if (engine) engine->setSimilarityThreshold(threshold);
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeSetBypassSpeakerGate(
        JNIEnv* /*env*/, jobject /*thiz*/, jboolean bypass) {
    AudioEngine* engine = getEngine();
    if (engine) engine->setBypassSpeakerGate(bypass == JNI_TRUE);
}

JNIEXPORT jfloat JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeGetCurrentLevel(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    return engine ? engine->getCurrentLevel() : 0.0f;
}

JNIEXPORT jfloat JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeGetCurrentGain(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    return engine ? engine->getCurrentGain() : 1.0f;
}

JNIEXPORT jlong JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeGetFramesRecorded(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    return engine ? static_cast<jlong>(engine->getFramesRecorded()) : 0;
}

JNIEXPORT jstring JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeGetLastError(
        JNIEnv* env, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    std::string err = engine ? engine->getLastError() : "Engine not initialized";
    return env->NewStringUTF(err.c_str());
}

JNIEXPORT jint JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeGetSampleRate(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    AudioEngine* engine = getEngine();
    return engine ? engine->getSampleRate() : 48000;
}

JNIEXPORT jint JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeReadVerificationSamples(
        JNIEnv* env, jobject /*thiz*/, jfloatArray outArray, jint maxSamples) {
    AudioEngine* engine = getEngine();
    if (!engine || !outArray || maxSamples <= 0) return 0;

    const jsize len = env->GetArrayLength(outArray);
    const jint toRead = std::min(maxSamples, static_cast<jint>(len));
    if (toRead <= 0) return 0;

    // Read into a temporary buffer then copy to Java array.
    // This is called from a background Kotlin thread, not the audio callback.
    std::vector<float> tmp(static_cast<size_t>(toRead));
    const size_t readCount = engine->readVerificationSamples(tmp.data(), static_cast<size_t>(toRead));
    if (readCount > 0) {
        env->SetFloatArrayRegion(outArray, 0, static_cast<jsize>(readCount), tmp.data());
    }
    return static_cast<jint>(readCount);
}

JNIEXPORT void JNICALL
Java_com_purevoice_recorder_audio_NativeAudioEngine_nativeDestroy(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(gEngineMutex);
    if (gEngine) {
        gEngine->stop();
        gEngine.reset();
    }
    LOGI("Engine destroyed");
}

} // extern "C"
