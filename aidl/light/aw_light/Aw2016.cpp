/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "Backend.h"

#include <fcntl.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>

namespace meizu::aw_light {
namespace {

class Aw2016 final : public Backend {
  public:
    ~Aw2016() override {
        if (mFd >= 0) close(mFd);
    }

    bool stop() override {
        mLastRgb = -1;
        mPreset = -1;
        return preset(0);
    }

    bool apply(const Output& output) override {
        if (output.type == Output::Type::Off) return stop();
        if (output.type == Output::Type::Hardware) {
            if (output.hardwarePreset < 6 || output.hardwarePreset > 15) {
                errno = EINVAL;
                return false;
            }
            if (mPreset == output.hardwarePreset) return true;
            return preset(output.hardwarePreset);
        }

        const Pixel& pixel = output.frame.front();
        int rgb = 0;
        for (uint8_t channel : pixel.color) {
            rgb = (rgb << 8) | ((channel * pixel.brightness + 30) / 60);
        }
        if (rgb == mLastRgb) return true;
        // sync_brightness takes the DT current index (2 = 5 mA) and one packed RGB value.
        char value[16];
        int size = snprintf(value, sizeof(value), "2 %06x\n", static_cast<unsigned>(rgb));
        int fd = TEMP_FAILURE_RETRY(open("/sys/class/leds/rgb_led/sync_brightness",
                                         O_WRONLY | O_CLOEXEC));
        if (fd < 0) return false;
        ssize_t written = TEMP_FAILURE_RETRY(write(fd, value, size));
        int error = written < 0 ? errno : EIO;
        close(fd);
        if (written != size) {
            errno = error;
            return false;
        }
        mLastRgb = rgb;
        mPreset = -1;
        return true;
    }

  private:
    bool preset(int id) {
        if (mFd < 0) mFd = TEMP_FAILURE_RETRY(open("/dev/aw2016_led", O_WRONLY | O_CLOEXEC));
        if (mFd < 0) return false;
        // The driver's aw_light ioctl takes the effect ID by value.
        if (TEMP_FAILURE_RETRY(ioctl(mFd, 0x2016, static_cast<unsigned long>(id))) < 0) {
            int error = errno;
            close(mFd);
            mFd = -1;
            errno = error;
            return false;
        }
        mLastRgb = -1;
        mPreset = id;
        return true;
    }

    int mFd = -1;
    int mPreset = -1;
    int mLastRgb = -1;
};

}  // namespace

std::unique_ptr<Backend> Backend::create(std::shared_ptr<const Catalog> /* catalog */) {
    return std::make_unique<Aw2016>();
}

}  // namespace meizu::aw_light
