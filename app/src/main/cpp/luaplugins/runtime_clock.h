// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once

#include <chrono>
#include <optional>
#include <time.h>

namespace androidlua::internal {
using CpuTime = std::chrono::nanoseconds;

inline std::optional<CpuTime> threadCpuTime() noexcept {
    timespec value{};
    if (clock_gettime(CLOCK_THREAD_CPUTIME_ID, &value) != 0) return {};
    return std::chrono::seconds(value.tv_sec) + std::chrono::nanoseconds(value.tv_nsec);
}
} // namespace androidlua::internal
