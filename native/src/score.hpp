// The variants of adscore_score, one per file.
#pragma once

#include <cstdint>

#include "adscore/adscore.h"

namespace adscore {

using ScoreFunction = void(const adscore_request& request, const std::int32_t* campaigns,
                           const std::int32_t* keyword_keys, std::int32_t count, float* chances);

ScoreFunction score_scalar;

#ifdef ADSCORE_X86
ScoreFunction score_avx2;

inline bool has_avx2() {
    return __builtin_cpu_supports("avx2") && __builtin_cpu_supports("fma");
}
#endif

}  // namespace adscore
