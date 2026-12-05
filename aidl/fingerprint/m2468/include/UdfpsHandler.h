// SPDX-License-Identifier: Apache-2.0
#pragma once

#include <cstdint>
#include <functional>

namespace meizu::fingerprint {

class UdfpsSensor {
  public:
    virtual void pointerDown(int32_t id, int32_t x, int32_t y, float minor, float major) = 0;
    virtual void pointerUp(int32_t id) = 0;

  protected:
    ~UdfpsSensor() = default;
};

class UdfpsHandler {
  public:
    using ReadyCallback = std::function<void(uint64_t epoch, bool ready)>;
    virtual ~UdfpsHandler() = default;
    virtual void setReadyCallback(ReadyCallback callback) = 0;
    virtual bool beginOperation() = 0;
    virtual void finishOperation(bool authenticated = false) = 0;
    virtual bool containsPoint(float x, float y) const = 0;
    virtual bool pointerDown(uint64_t epoch, int32_t id, int32_t x, int32_t y,
                             float minor, float major) = 0;
    // With no ID, release whichever pointer is active (cancel, close or display off).
    virtual void pointerUp(int32_t id = -1) = 0;
    // Binder can invalidate a press while the panel is waiting for illumination.
    virtual void invalidateReady() = 0;
    // Called on the session executor before acting on a ready or timeout callback.
    virtual bool consumeReady(uint64_t epoch) = 0;
};

struct UdfpsHandlerFactory {
    UdfpsHandler* (*create)(UdfpsSensor& sensor);
    void (*destroy)(UdfpsHandler* handler);
};

extern "C" __attribute__((visibility("default"))) const UdfpsHandlerFactory UDFPS_HANDLER_FACTORY;

}  // namespace meizu::fingerprint
