// The formula for eight campaigns at a time.
//
// With tables of the usual size three quarters of the time is spent waiting for memory. That is why there is no variant
// for AVX-512: one was written, and with sixteen campaigns at a time it was no faster than this one.
//
// This file alone is compiled for AVX2, so it must not use inline functions that other files use as well. The linker
// keeps only one copy of those, and if it kept the one from here, the library would crash on older processors.
#include <immintrin.h>

#include <cstring>

#include "adscore/features.hpp"
#include "score.hpp"

namespace {

constexpr std::int32_t kWidth = 8;

__m256i all(std::uint32_t value) {
    return _mm256_set1_epi32(static_cast<int>(value));
}

__m256i load(const std::int32_t* from) {
    return _mm256_loadu_si256(reinterpret_cast<const __m256i*>(from));
}

// adscore::mix
__m256i mix_eight(__m256i h) {
    h = _mm256_xor_si256(h, _mm256_srli_epi32(h, 16));
    h = _mm256_mullo_epi32(h, all(adscore::kMixFirst));
    h = _mm256_xor_si256(h, _mm256_srli_epi32(h, 13));
    h = _mm256_mullo_epi32(h, all(adscore::kMixSecond));
    return _mm256_xor_si256(h, _mm256_srli_epi32(h, 16));
}

__m256 weights_at(const float* table, __m256i hashes, std::uint32_t mask) {
    return _mm256_i32gather_ps(table, _mm256_and_si256(hashes, all(mask)), sizeof(float));
}

// The polynomial of the Cephes library for e^r with |r| < 0.35, from the highest power down.
constexpr float kExponential[] = {1.9875691500e-4F,
                                  1.3981999507e-3F,
                                  8.3334519073e-3F,
                                  4.1665795894e-2F,
                                  1.6666665459e-1F,
                                  5.0000001201e-1F,
                                  1.0F,
                                  1.0F};

// e^x: x is split into n * ln 2 + r. The largest relative error is about 2e-7, close to that of a float itself.
__m256 exponential(__m256 x) {
    x = _mm256_min_ps(_mm256_max_ps(x, _mm256_set1_ps(-87.0F)), _mm256_set1_ps(87.0F));
    const __m256 n = _mm256_round_ps(_mm256_mul_ps(x, _mm256_set1_ps(1.44269504088896341F)),
                                     _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC);
    // ln 2 in two parts, so that n * ln 2 loses nothing to rounding.
    __m256 r = _mm256_fnmadd_ps(n, _mm256_set1_ps(0.693359375F), x);
    r = _mm256_fnmadd_ps(n, _mm256_set1_ps(-2.12194440e-4F), r);
    __m256 p = _mm256_setzero_ps();
    for (const float next : kExponential) {
        p = _mm256_fmadd_ps(p, r, _mm256_set1_ps(next));
    }
    // Adds n to the exponent of the float, which multiplies it by 2^n.
    const __m256i exponent = _mm256_slli_epi32(_mm256_cvtps_epi32(n), 23);
    return _mm256_castsi256_ps(_mm256_add_epi32(_mm256_castps_si256(p), exponent));
}

void score_eight(const adscore_request& request, const std::int32_t* campaigns, const std::int32_t* keyword_keys,
                 float* chances) {
    const __m256i campaign = load(campaigns);
    const __m256i spread = _mm256_mullo_epi32(campaign, all(adscore::kGolden));
    __m256 logit = _mm256_add_ps(_mm256_set1_ps(request.shared_logit),
                                 weights_at(request.campaign_weights, mix_eight(campaign), request.campaign_mask));
    const __m256i keys[] = {all(request.slot_key), all(request.country_key), all(request.device_key),
                            load(keyword_keys)};
    for (const __m256i key : keys) {
        const __m256i cross = mix_eight(_mm256_xor_si256(spread, key));
        logit = _mm256_add_ps(logit, weights_at(request.pair_weights, cross, request.pair_mask));
    }
    const __m256 one = _mm256_set1_ps(1.0F);
    const __m256 odds_against = exponential(_mm256_sub_ps(_mm256_setzero_ps(), logit));
    _mm256_storeu_ps(chances, _mm256_div_ps(one, _mm256_add_ps(one, odds_against)));
}

}  // namespace

void adscore::score_avx2(const adscore_request& request, const std::int32_t* campaigns,
                         const std::int32_t* keyword_keys, std::int32_t count, float* chances) {
    std::int32_t i = 0;
    for (; i + kWidth <= count; i += kWidth) {
        score_eight(request, campaigns + i, keyword_keys + i, chances + i);
    }
    if (i < count) {
        // The rest is scored as a full eight with campaign 0 in the empty places.
        const auto rest = static_cast<std::size_t>(count - i);
        std::int32_t last_campaigns[kWidth] = {};
        std::int32_t last_keys[kWidth] = {};
        float last_chances[kWidth];
        std::memcpy(last_campaigns, campaigns + i, rest * sizeof(std::int32_t));
        std::memcpy(last_keys, keyword_keys + i, rest * sizeof(std::int32_t));
        score_eight(request, last_campaigns, last_keys, last_chances);
        std::memcpy(chances + i, last_chances, rest * sizeof(float));
    }
}
