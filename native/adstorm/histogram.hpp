// Counts durations without keeping them.
#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace adstorm {

// Every power of two is cut into 128 buckets of equal width, so a value is never off by more than 0.8% however large it
// is, and a hundred million of them take 64 KiB.
class Histogram {
public:
    Histogram();

    void add(std::int64_t nanos);
    void add(const Histogram& other);

    [[nodiscard]] std::uint64_t count() const { return count_; }
    [[nodiscard]] std::int64_t max() const { return max_; }
    // The value that this share of all values does not exceed. 0 if there are none.
    [[nodiscard]] std::int64_t at_share(double share) const;

private:
    static constexpr int kStepBits = 7;

    static std::size_t bucket_of(std::int64_t nanos);
    static std::int64_t highest_in(std::size_t bucket);

    std::vector<std::uint64_t> buckets_;
    std::uint64_t count_ = 0;
    std::int64_t max_ = 0;
};

}  // namespace adstorm
