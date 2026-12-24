// What the model learns from: ads that were seen, and whether they were clicked.
#pragma once

#include <cstdint>
#include <istream>
#include <vector>

namespace adtrain {

struct Sample {
    std::int64_t time_ms = 0;
    std::uint64_t keyword = 0;
    std::uint32_t campaign = 0;
    std::uint32_t slot = 0;
    std::uint32_t country = 0;  // see adscore::country_code
    std::uint32_t device = 0;
    bool clicked = false;
};

// Reads the rows of scripts/training_rows.sql in ClickHouse's RowBinary format: numbers in little-endian order, one
// after another, 28 bytes per row.
//
//   Int64 time in ms | UInt32 campaign | UInt32 slot | FixedString(2) country | UInt8 device | UInt64 keyword | UInt8
//   clicked
//
// Throws std::runtime_error if the rows are cut, out of the order of time or not of this form.
std::vector<Sample> read_samples(std::istream& in);

inline constexpr std::size_t kRowBytes = 28;

}  // namespace adtrain
