/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include "AwLight.h"

namespace meizu::aw_light {

class Backend {
  public:
    virtual ~Backend() = default;
    virtual bool apply(const Output& output) = 0;
    virtual bool stop() = 0;

    static std::unique_ptr<Backend> create(std::shared_ptr<const Catalog> catalog);
};

}  // namespace meizu::aw_light
