/*
 * SPDX-FileCopyrightText: 2019 The Android Open Source Project
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "Sensor.h"

#include <android/hardware/sensors/1.0/types.h>
#include <fcntl.h>
#include <linux/input.h>
#include <log/log.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <utils/SystemClock.h>

#include <cerrno>
#include <cstring>
#include <string>

namespace android::hardware::sensors::V2_1::subhal::implementation {
namespace {

using ::android::hardware::sensors::V1_0::SensorFlagBits;
using ::android::hardware::sensors::V2_1::SensorType;

constexpr char kInputDeviceName[] = "main_touch";
constexpr int32_t kSensorType = static_cast<int32_t>(SensorType::DEVICE_PRIVATE_BASE) + 100;

int openInputDevice() {
    for (int index = 0; index < 64; index++) {
        std::string path = "/dev/input/event" + std::to_string(index);
        int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (fd < 0) {
            continue;
        }

        char name[80] = {};
        if (ioctl(fd, EVIOCGNAME(sizeof(name)), name) >= 0 && strcmp(name, kInputDeviceName) == 0) {
            return fd;
        }
        close(fd);
    }

    ALOGE("Unable to find input device %s", kInputDeviceName);
    return -1;
}

bool readGestureEnabled(const char* path, bool* enabled) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        ALOGE("Unable to open %s: %s", path, strerror(errno));
        return false;
    }

    char buffer[16] = {};
    ssize_t size = read(fd, buffer, sizeof(buffer) - 1);
    int savedErrno = errno;
    close(fd);
    if (size <= 0) {
        ALOGE("Unable to read %s: %s", path, size < 0 ? strerror(savedErrno) : "empty value");
        return false;
    }

    if (buffer[0] == '1' || strncmp(buffer, "enable", 6) == 0) {
        *enabled = true;
        return true;
    }
    if (buffer[0] == '0' || strncmp(buffer, "disable", 7) == 0) {
        *enabled = false;
        return true;
    }
    ALOGE("Invalid gesture state: %s", buffer);
    return false;
}

bool writeGestureEnabled(const char* path, bool enabled) {
    int fd = open(path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        ALOGE("Unable to open %s: %s", path, strerror(errno));
        return false;
    }

    const char value = enabled ? '1' : '0';
    ssize_t size = write(fd, &value, sizeof(value));
    close(fd);
    if (size != static_cast<ssize_t>(sizeof(value))) {
        ALOGE("Unable to write %s: %zd bytes", path, size);
        return false;
    }
    return true;
}

}  // namespace

TapSensor::TapSensor(int32_t sensorHandle, ISensorsEventCallback* callback, const char* name,
                     const char* type, const char* gesturePath, std::unique_ptr<Gesture> gesture)
    : mCallback(callback), mGesturePath(gesturePath), mGesture(std::move(gesture)) {
    mSensorInfo.sensorHandle = sensorHandle;
    mSensorInfo.name = name;
    mSensorInfo.vendor = "The LineageOS Project";
    mSensorInfo.version = 1;
    mSensorInfo.type = static_cast<SensorType>(kSensorType + sensorHandle);
    mSensorInfo.typeAsString = type;
    mSensorInfo.minDelay = -1;
    mSensorInfo.flags = static_cast<uint32_t>(SensorFlagBits::ONE_SHOT_MODE) |
                        static_cast<uint32_t>(SensorFlagBits::WAKE_UP);

    if (pipe2(mWakePipe, O_CLOEXEC | O_NONBLOCK) < 0) {
        ALOGE("Unable to initialize tap sensor: %s", strerror(errno));
        return;
    }

    mInputFd = openInputDevice();
    mSensorInfo.maxRange = mGesture->maxRange();
    mSensorInfo.resolution = mGesture->resolution();
    mThread = std::thread(&TapSensor::run, this);
}

TapSensor::~TapSensor() {
    {
        std::lock_guard<std::mutex> lock(mStateMutex);
        if (mEnabled || mDisablePending) {
            updateGestureEnabled(false);
            mEnabled = false;
        }
        mStopThread = true;
    }
    wakeThread();
    if (mThread.joinable()) mThread.join();
    if (mInputFd >= 0) close(mInputFd);
    for (int fd : mWakePipe) {
        if (fd >= 0) close(fd);
    }
}

bool TapSensor::opened() const {
    return mWakePipe[0] >= 0 && mWakePipe[1] >= 0;
}

const SensorInfo& TapSensor::getSensorInfo() const {
    return mSensorInfo;
}

Result TapSensor::activate(bool enable) {
    std::lock_guard<std::mutex> lock(mStateMutex);
    if (mEnabled == enable && !mDisablePending) {
        return Result::OK;
    }
    if (enable) {
        readInputEvents();
        mGesture->sync(mInputFd);
    }
    mGesture->reset();
    if (!updateGestureEnabled(enable)) return Result::INVALID_OPERATION;
    mEnabled = enable;
    mDisablePending = false;
    wakeThread();
    return Result::OK;
}

Result TapSensor::batch(int64_t /* samplingPeriodNs */) {
    return Result::OK;
}

Result TapSensor::flush() {
    return Result::BAD_VALUE;
}

Result TapSensor::injectEvent(const Event& /* event */) {
    return Result::INVALID_OPERATION;
}

void TapSensor::setOperationMode(OperationMode mode) {
    {
        std::lock_guard<std::mutex> lock(mStateMutex);
        mMode = mode;
    }
    wakeThread();
}

bool TapSensor::updateGestureEnabled(bool enable) {
    if (mGesturePath.empty()) {
        return true;
    }
    bool current;
    if (!readGestureEnabled(mGesturePath.c_str(), &current)) {
        return false;
    }
    return current == enable || writeGestureEnabled(mGesturePath.c_str(), enable);
}

void TapSensor::readInputEvents(Event* trigger) {
    if (mInputFd < 0) return;
    input_event events[32];
    ssize_t size;
    while ((size = TEMP_FAILURE_RETRY(read(mInputFd, events, sizeof(events)))) > 0) {
        for (size_t i = 0; i < static_cast<size_t>(size) / sizeof(input_event); ++i) {
            const auto& event = events[i];
            if (event.type == EV_SYN && event.code == SYN_DROPPED) {
                mGesture->reset();
                mInputSyncDropped = true;
            } else if (mInputSyncDropped) {
                if (event.type == EV_SYN && event.code == SYN_REPORT) {
                    mGesture->sync(mInputFd);
                    mInputSyncDropped = false;
                }
            } else if (trigger && mGesture->process(event, &trigger->u.data[0])) {
                trigger->sensorHandle = mSensorInfo.sensorHandle;
                trigger->sensorType = mSensorInfo.type;
                trigger->timestamp = ::android::elapsedRealtimeNano();
                trigger = nullptr;
            }
        }
    }
}

void TapSensor::run() {
    std::unique_lock lock(mStateMutex);
    while (!mStopThread) {
        const bool active = mEnabled && mMode == OperationMode::NORMAL;
        if (active && mInputFd < 0) {
            mInputFd = openInputDevice();
            mGesture->sync(mInputFd);
            mGesture->reset();
            mInputSyncDropped = false;
        }
        pollfd fds[] = {{mWakePipe[0], POLLIN, 0}, {active ? mInputFd : -1, POLLIN, 0}};
        const int timeout = (active && mInputFd < 0) || mDisablePending ? 1000 : -1;
        lock.unlock();
        int result = TEMP_FAILURE_RETRY(poll(fds, 2, timeout));
        lock.lock();
        if (result < 0) {
            ALOGE("Input poll failed: %s", strerror(errno));
            return;
        }
        if (mDisablePending && updateGestureEnabled(false)) mDisablePending = false;
        if (fds[0].revents & POLLIN) {
            char values[16];
            while (read(mWakePipe[0], values, sizeof(values)) > 0) {
            }
            continue;
        }
        if (fds[1].revents & (POLLERR | POLLHUP | POLLNVAL)) {
            close(mInputFd);
            mInputFd = -1;
            continue;
        }
        if (!(fds[1].revents & POLLIN) || !mEnabled || mMode != OperationMode::NORMAL) continue;
        Event event{};
        readInputEvents(&event);
        if (!event.sensorHandle) continue;
        mDisablePending = !updateGestureEnabled(false);
        mEnabled = false;
        mCallback->postEvents({event}, true);
    }
}

void TapSensor::wakeThread() {
    if (mWakePipe[1] < 0) {
        return;
    }
    char value = 1;
    TEMP_FAILURE_RETRY(write(mWakePipe[1], &value, sizeof(value)));
}

}  // namespace android::hardware::sensors::V2_1::subhal::implementation
