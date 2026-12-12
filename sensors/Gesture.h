/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <linux/input.h>
#include <cstdint>

namespace android::hardware::sensors::V2_1::subhal::implementation {

class Gesture {
  public:
    virtual ~Gesture() = default;
    virtual void reset() {}
    virtual void sync(int /* fd */) {}
    virtual float resolution() const { return 1; }
    virtual float maxRange() const { return 1; }
    virtual bool process(const input_event& event, float* data) = 0;
};

class DoubleTap final : public Gesture {
  public:
    void reset() override { mDown = mLastTap = -1; }

    bool process(const input_event& event, float* data) override {
        if (event.type != EV_KEY) return false;
        if (event.code == KEY_NEXT_FAVORITE && event.value == 1) {
            data[0] = 1;
            return true;
        }
        // In the fingerprint area the touch controller reports contacts instead of taps.
        if (event.code != KEY_PAUSE_RECORD) return false;
        const int64_t now = int64_t(event.time.tv_sec) * 1000000 + event.time.tv_usec;
        if (event.value == 1 && mDown < 0) mDown = now;
        if (event.value != 0 || mDown < 0) return false;
        const auto duration = now - mDown;
        mDown = -1;
        if (duration < 0 || duration > 250000) {
            mLastTap = -1;
            return false;
        }
        const auto interval = now - mLastTap;
        if (mLastTap >= 0 && interval >= 40000 && interval <= 400000) {
            mLastTap = -1;
            data[0] = 1;
            return true;
        }
        mLastTap = now;
        return false;
    }

  private:
    int64_t mDown = -1;
    int64_t mLastTap = -1;
};

class SingleTap final : public Gesture {
  public:
    bool process(const input_event& event, float* data) override {
        if (event.type != EV_KEY || event.code != KEY_STOP_RECORD || event.value != 1) return false;
        // main_touch omits coordinates. SystemUI uses -1 for an unknown position.
        data[0] = data[1] = -1;
        return true;
    }
};

}  // namespace android::hardware::sensors::V2_1::subhal::implementation
