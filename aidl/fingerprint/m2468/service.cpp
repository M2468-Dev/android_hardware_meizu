// SPDX-License-Identifier: Apache-2.0
#define LOG_TAG "MeizuFingerprint"
#include "Fingerprint.h"

#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <android/log.h>
#include <dlfcn.h>
#include <string>
#include <utility>

namespace fp = aidl::android::hardware::biometrics::fingerprint;

int main() {
    using namespace meizu::fingerprint;
    // Keep the library mapped while Binder or the executor can still own a session.
    void* library = dlopen("libudfpshandler.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "Load libudfpshandler.so: %s", dlerror());
        return 1;
    }
    auto* factory = static_cast<const UdfpsHandlerFactory*>(dlsym(library, "UDFPS_HANDLER_FACTORY"));
    if (!factory || !factory->create || !factory->destroy) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "Invalid UDFPS_HANDLER_FACTORY");
        dlclose(library);
        return 1;
    }
    auto backend = std::make_shared<AncBackend>();
    if (!backend->open()) return 1;
    auto service = ndk::SharedRefBase::make<Fingerprint>(std::move(backend), *factory);
    ABinderProcess_setThreadPoolMaxThreadCount(2);
    std::string instance = std::string(fp::IFingerprint::descriptor) + "/default";
    binder_status_t rc = AServiceManager_addService(service->asBinder().get(), instance.c_str());
    if (rc != STATUS_OK) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "Register fingerprint service: %d", rc);
        return 1;
    }
    ABinderProcess_joinThreadPool();
    return 1;
}
