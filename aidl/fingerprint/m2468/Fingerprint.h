// SPDX-License-Identifier: Apache-2.0
#pragma once

#include "Session.h"
#include <aidl/android/hardware/biometrics/fingerprint/BnFingerprint.h>
#include <memory>
#include <mutex>
#include <utility>
#include <vector>

namespace meizu::fingerprint {

class Fingerprint final : public fp::BnFingerprint {
  public:
    Fingerprint(std::shared_ptr<AncBackend> backend, const UdfpsHandlerFactory& factory)
        : mBackend(std::move(backend)), mHandlerFactory(factory) {}
    ndk::ScopedAStatus getSensorProps(std::vector<fp::SensorProps>* result) override;
    ndk::ScopedAStatus createSession(int32_t sensorId, int32_t userId,
                const std::shared_ptr<fp::ISessionCallback>& callback,
                std::shared_ptr<fp::ISession>* result) override;

  private:
    std::shared_ptr<AncBackend> mBackend;
    const UdfpsHandlerFactory& mHandlerFactory;
    std::mutex mMutex;
    std::shared_ptr<Session> mSession;
};

}  // namespace meizu::fingerprint
