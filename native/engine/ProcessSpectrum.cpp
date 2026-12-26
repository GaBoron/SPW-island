// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <audioclientactivationparams.h>
#include <winrt/base.h>
#include <jni.h>
#include <cstdio>
#include <memory>
#include "Spectrum.h"

namespace {
using namespace winrt;

// WASAPI owns a reference to the callback until activation completes. It must
// never refer to the session, worker stack or JVM after a cancellation.
struct Activation : implements<Activation, IActivateAudioInterfaceCompletionHandler> {
    handle completed{check_pointer(CreateEventW(nullptr, TRUE, FALSE, nullptr))};
    HRESULT result = E_PENDING;
    com_ptr<IUnknown> client;

    HRESULT __stdcall ActivateCompleted(IActivateAudioInterfaceAsyncOperation* operation) noexcept override {
        HRESULT status = E_FAIL;
        const HRESULT call = operation->GetActivateResult(&status, client.put());
        result = FAILED(call) ? call : status;
        SetEvent(completed.get());
        return S_OK;
    }
};

struct Session {
    handle stopped{check_pointer(CreateEventW(nullptr, TRUE, FALSE, nullptr))};
    handle ready{check_pointer(CreateEventW(nullptr, FALSE, FALSE, nullptr))};
    com_ptr<IAudioClient> client;
    com_ptr<IAudioCaptureClient> capture;
    audio::Spectrum analyzer;
    ULONGLONG last = 0;
    bool running = false;

    ~Session() {
        if (running) client->Stop();
    }

    bool start() {
        AUDIOCLIENT_ACTIVATION_PARAMS params{};
        params.ActivationType = AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK;
        params.ProcessLoopbackParams = {GetCurrentProcessId(), PROCESS_LOOPBACK_MODE_INCLUDE_TARGET_PROCESS_TREE};
        PROPVARIANT blob{};
        blob.vt = VT_BLOB;
        blob.blob = {sizeof(params), reinterpret_cast<BYTE*>(&params)};
        auto completion = make_self<Activation>();
        com_ptr<IActivateAudioInterfaceAsyncOperation> operation;
        check_hresult(ActivateAudioInterfaceAsync(VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK, __uuidof(IAudioClient),
                      &blob, completion.get(), operation.put()));
        HANDLE events[] = {stopped.get(), completion->completed.get()};
        const auto status = WaitForMultipleObjects(2, events, FALSE, 10000);
        if (status == WAIT_OBJECT_0) return false;
        if (status == WAIT_TIMEOUT) throw_hresult(HRESULT_FROM_WIN32(ERROR_TIMEOUT));
        check_bool(status == WAIT_OBJECT_0 + 1);
        check_hresult(completion->result);
        if (!completion->client) throw_hresult(E_NOINTERFACE);
        client = completion->client.as<IAudioClient>();
        WAVEFORMATEX format{WAVE_FORMAT_PCM, 2, 44100, 176400, 4, 16, 0};
        const DWORD flags = AUDCLNT_STREAMFLAGS_LOOPBACK | AUDCLNT_STREAMFLAGS_EVENTCALLBACK |
                            AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM;
        check_hresult(client->Initialize(AUDCLNT_SHAREMODE_SHARED, flags, 0, 0, &format, nullptr));
        check_hresult(client->GetService(__uuidof(IAudioCaptureClient), capture.put_void()));
        check_hresult(client->SetEventHandle(ready.get()));
        check_hresult(client->Start());
        running = true;
        last = GetTickCount64();
        return true;
    }

    bool read(audio::Bands& levels) {
        HANDLE events[] = {stopped.get(), ready.get()};
        for (;;) {
            const auto status = WaitForMultipleObjects(2, events, FALSE, 100);
            if (status == WAIT_OBJECT_0) return false;
            check_bool(status == WAIT_OBJECT_0 + 1 || status == WAIT_TIMEOUT);
            bool changed = false;
            for (;;) {
                UINT32 frames{};
                check_hresult(capture->GetNextPacketSize(&frames));
                if (!frames) break;
                if (WaitForSingleObject(stopped.get(), 0) == WAIT_OBJECT_0) return false;
                BYTE* data{};
                DWORD flags{};
                const auto hr = capture->GetBuffer(&data, &frames, &flags, nullptr, nullptr);
                if (hr == AUDCLNT_S_BUFFER_EMPTY) break;
                check_hresult(hr);
                if (flags & AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY) analyzer.reset();
                const auto stereo = flags & AUDCLNT_BUFFERFLAGS_SILENT ? nullptr : reinterpret_cast<int16_t*>(data);
                changed |= analyzer.push(stereo, frames, levels);
                check_hresult(capture->ReleaseBuffer(frames));
            }
            const auto now = GetTickCount64();
            if (changed || now - last >= 150) {
                if (!changed) analyzer.reset();
                last = now;
                return true;
            }
        }
    }
};

void failure(JNIEnv* env, const char* action) {
    char message[96];
    std::snprintf(message, sizeof(message), "WASAPI %s (0x%08X)", action, static_cast<unsigned>(to_hresult()));
    if (auto cls = env->FindClass("java/lang/IllegalStateException")) env->ThrowNew(cls, message);
}
}

// One JVM worker owns COM, the audio clients and destruction. Only signal()
// is called from another thread, while Kotlin holds the session lock.
extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_ProcessSpectrum_create(JNIEnv* env, jobject) {
    try {
        auto session = std::make_unique<Session>();
        check_hresult(CoInitializeEx(nullptr, COINIT_MULTITHREADED));
        return reinterpret_cast<jlong>(session.release());
    } catch (...) {
        failure(env, "setup");
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_ProcessSpectrum_start(JNIEnv* env, jobject, jlong handle) {
    try {
        return reinterpret_cast<Session*>(handle)->start() ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        failure(env, "activation");
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_ProcessSpectrum_read(JNIEnv* env, jobject, jlong handle, jfloatArray output) {
    try {
        if (env->GetArrayLength(output) != 5) throw_hresult(E_INVALIDARG);
        audio::Bands levels{};
        auto& session = *reinterpret_cast<Session*>(handle);
        if (!session.read(levels)) return JNI_FALSE;
        const float impact = session.analyzer.takeImpact();
        env->SetFloatArrayRegion(output, 0, 4, levels.data());
        env->SetFloatArrayRegion(output, 4, 1, &impact);
        return JNI_TRUE;
    } catch (...) {
        failure(env, "read");
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_ProcessSpectrum_signal(JNIEnv*, jobject, jlong handle) {
    SetEvent(reinterpret_cast<Session*>(handle)->stopped.get());
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_ProcessSpectrum_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Session*>(handle);
    CoUninitialize();
}
