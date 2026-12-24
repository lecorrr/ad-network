#include "histogram.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <cmath>
#include <random>
#include <vector>

namespace adstorm {
namespace {

TEST(Histogram, IsExactForSmallNumbers) {
    Histogram histogram;
    for (int i = 1; i <= 200; i++) {
        histogram.add(i);
    }
    EXPECT_EQ(histogram.count(), 200U);
    EXPECT_EQ(histogram.at_share(0.5), 100);
    EXPECT_EQ(histogram.at_share(0.99), 198);
    EXPECT_EQ(histogram.at_share(1), 200);
    EXPECT_EQ(histogram.at_share(0), 1);
}

TEST(Histogram, IsNeverOffByMoreThanItSays) {
    std::mt19937_64 random(3);
    std::lognormal_distribution<double> durations(13, 2);  // from microseconds to seconds
    Histogram histogram;
    std::vector<std::int64_t> values(50'000);
    for (std::int64_t& value : values) {
        value = static_cast<std::int64_t>(durations(random));
        histogram.add(value);
    }
    std::sort(values.begin(), values.end());
    for (const double share : {0.01, 0.1, 0.5, 0.9, 0.99, 0.999, 1.0}) {
        const auto rank = static_cast<std::size_t>(std::ceil(share * static_cast<double>(values.size()))) - 1;
        const auto exact = static_cast<double>(values[rank]);
        EXPECT_GE(static_cast<double>(histogram.at_share(share)), exact) << share;
        EXPECT_LE(static_cast<double>(histogram.at_share(share)), exact * 1.008) << share;
    }
    EXPECT_EQ(histogram.max(), values.back());
}

TEST(Histogram, AddsUpWithAnother) {
    Histogram one;
    Histogram other;
    one.add(10);
    other.add(30);
    other.add(1'000'000'000'000);
    one.add(other);
    EXPECT_EQ(one.count(), 3U);
    EXPECT_EQ(one.at_share(0.5), 30);
    EXPECT_EQ(one.max(), 1'000'000'000'000);
}

TEST(Histogram, TakesTheLargestNumberAndNothing) {
    Histogram histogram;
    EXPECT_EQ(histogram.at_share(0.5), 0);
    histogram.add(std::numeric_limits<std::int64_t>::max());
    histogram.add(-5);  // a clock that went back
    EXPECT_EQ(histogram.at_share(0.1), 0);
    EXPECT_EQ(histogram.at_share(1), std::numeric_limits<std::int64_t>::max());
}

}  // namespace
}  // namespace adstorm
