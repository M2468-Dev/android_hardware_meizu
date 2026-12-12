/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include "Gesture.h"

#include <sys/ioctl.h>
#include <algorithm>

namespace android::hardware::sensors::V2_1::subhal::implementation {

class Udfps final : public Gesture {
  public:
    explicit Udfps(int unitsPerPixel) : mScale(std::max(1, unitsPerPixel)) {}

    void sync(int fd) override {
        // Goodix uses slot zero and evdev may omit unchanged coordinates across contacts.
        input_absinfo slot{};
        mSlot = ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &slot) == 0 ? slot.value : 0;
        mX = readAxis(fd, ABS_MT_POSITION_X);
        mY = readAxis(fd, ABS_MT_POSITION_Y);
    }

    float resolution() const override { return 1.0f / mScale; }

    // Goodix encodes both axes as unsigned 16-bit values, even before input is ready.
    float maxRange() const override { return UINT16_MAX / mScale; }

    bool process(const input_event& event, float* data) override {
        if (event.type == EV_ABS) {
            if (event.code == ABS_MT_SLOT) mSlot = event.value;
            if (mSlot == 0 && event.code == ABS_MT_POSITION_X) mX = event.value;
            if (mSlot == 0 && event.code == ABS_MT_POSITION_Y) mY = event.value;
        }
        if (event.type != EV_KEY || event.code != KEY_PAUSE_RECORD || event.value != 1 || mX < 0 ||
            mY < 0)
            return false;
        data[0] = mX / mScale;
        data[1] = mY / mScale;
        return true;
    }

  private:
    static int readAxis(int fd, int axis) {
        int32_t request[2] = {axis, 0};
        return ioctl(fd, EVIOCGMTSLOTS(sizeof(request)), request) == 0 ? request[1] : -1;
    }

    const float mScale;
    int mSlot = 0;
    int mX = -1;
    int mY = -1;
};

}  // namespace android::hardware::sensors::V2_1::subhal::implementation
