// Where the click model keeps what it knows about a slot, a country, a campaign. The Java class Features says the same,
// and a model is worthless if the two disagree: ClickModelTest and features_test.cpp hold both to one table of answers.
#pragma once

#include <cstdint>

namespace adscore {

inline constexpr std::uint32_t kSlot = 1;
inline constexpr std::uint32_t kCountry = 2;
inline constexpr std::uint32_t kDevice = 3;
inline constexpr std::uint32_t kHour = 4;
inline constexpr std::uint32_t kKeyword = 5;

inline constexpr std::uint32_t kGolden = 0x9E3779B1;
inline constexpr std::uint32_t kMixFirst = 0x85EBCA6B;
inline constexpr std::uint32_t kMixSecond = 0xC2B2AE35;

// The number for a country that is not known, after 26 * 26 pairs of letters.
inline constexpr std::uint32_t kUnknownCountry = 26 * 26;

// The last step of MurmurHash3: every bit of the input changes about half of the output.
constexpr std::uint32_t mix(std::uint32_t h) {
    h ^= h >> 16;
    h *= kMixFirst;
    h ^= h >> 13;
    h *= kMixSecond;
    return h ^ (h >> 16);
}

constexpr std::uint32_t key(std::uint32_t field, std::uint32_t value) {
    return mix(field * kGolden + value);
}

constexpr std::uint32_t keyword_key(std::uint64_t hash) {
    return key(kKeyword, static_cast<std::uint32_t>(hash ^ (hash >> 32)));
}

// The place of "this campaign, together with that key", before it is cut to the size of the table.
constexpr std::uint32_t cross(std::uint32_t campaign, std::uint32_t key) {
    return mix((campaign * kGolden) ^ key);
}

constexpr std::uint32_t country_code(char first, char second) {
    const bool letters = first >= 'A' && first <= 'Z' && second >= 'A' && second <= 'Z';
    return letters ? static_cast<std::uint32_t>((first - 'A') * 26 + (second - 'A')) : kUnknownCountry;
}

}  // namespace adscore
