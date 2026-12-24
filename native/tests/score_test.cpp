#include <gtest/gtest.h>

#include <cmath>
#include <cstdint>
#include <ostream>
#include <random>
#include <string>
#include <vector>

#include "adscore/adscore.h"
#include "adscore/features.hpp"
#include "score.hpp"

namespace adscore {
namespace {

struct Variant {
    std::string name;
    ScoreFunction* score;
    bool runs_here;
};

// The name that GoogleTest prints.
void PrintTo(const Variant& variant, std::ostream* out) {  // NOLINT(readability-identifier-naming)
    *out << variant.name;
}

std::vector<Variant> variants() {
    std::vector<Variant> all = {{"scalar", score_scalar, true}};
#ifdef ADSCORE_X86
    all.push_back({"avx2", score_avx2, has_avx2()});
#endif
    return all;
}

class Score : public testing::TestWithParam<Variant> {
protected:
    static constexpr std::size_t kCampaigns = 1U << 10;
    static constexpr std::size_t kPairs = 1U << 14;

    void SetUp() override {
        if (!GetParam().runs_here) {
            GTEST_SKIP() << "this processor has no " << GetParam().name;
        }
        for (float& weight : campaign_weights_) {
            weight = weights_(random_);
        }
        for (float& weight : pair_weights_) {
            weight = weights_(random_);
        }
    }

    adscore_request request(float shared_logit) {
        return {campaign_weights_.data(), pair_weights_.data(), kCampaigns - 1, kPairs - 1, shared_logit,
                key(kSlot, 31),           key(kCountry, 520),   key(kDevice, 1)};
    }

    // The formula with double precision, apart from the code that is tested.
    [[nodiscard]] double expected(const adscore_request& request, std::int32_t campaign,
                                  std::int32_t keyword_key) const {
        const auto id = static_cast<std::uint32_t>(campaign);
        double logit = request.shared_logit;
        logit += campaign_weights_[mix(id) % kCampaigns];
        for (const std::uint32_t key :
             {request.slot_key, request.country_key, request.device_key, static_cast<std::uint32_t>(keyword_key)}) {
            logit += pair_weights_[cross(id, key) % kPairs];
        }
        return 1 / (1 + std::exp(-logit));
    }

    std::mt19937 random_{7};
    std::uniform_real_distribution<float> weights_{-0.5F, 0.5F};
    std::vector<float> campaign_weights_ = std::vector<float>(kCampaigns);
    std::vector<float> pair_weights_ = std::vector<float>(kPairs);
};

// Every length up to more than two vectors, so every size of the rest is there.
TEST_P(Score, IsTheFormulaForAnyNumberOfCampaigns) {
    std::uniform_int_distribution<std::int32_t> any;
    for (std::int32_t count = 0; count <= 20; count++) {
        const adscore_request request = this->request(-4.0F);
        std::vector<std::int32_t> campaigns(static_cast<std::size_t>(count));
        std::vector<std::int32_t> keys(campaigns.size());
        for (std::size_t i = 0; i < campaigns.size(); i++) {
            campaigns[i] = any(random_);
            keys[i] = any(random_) * (any(random_) % 2 == 0 ? 1 : -1);
        }
        std::vector<float> chances(campaigns.size() + 1, -1.0F);

        GetParam().score(request, campaigns.data(), keys.data(), count, chances.data());

        for (std::size_t i = 0; i < campaigns.size(); i++) {
            const double chance = expected(request, campaigns[i], keys[i]);
            EXPECT_NEAR(chances[i], chance, chance * 2e-6) << "campaign " << i << " of " << count;
        }
        EXPECT_EQ(chances.back(), -1.0F) << "wrote beyond the end";
    }
}

TEST_P(Score, StaysAChanceForLogitsFarOut) {
    const std::int32_t campaign = 5;
    const std::int32_t key = 6;
    for (float logit = -80; logit <= 80; logit += 0.37F) {
        const adscore_request request = this->request(logit);
        float chance = -1;
        GetParam().score(request, &campaign, &key, 1, &chance);
        const double exact = expected(request, campaign, key);
        EXPECT_NEAR(chance, exact, exact * 2e-5) << "for a logit of " << logit;
    }
    for (const float logit : {-1000.0F, 1000.0F}) {
        const adscore_request request = this->request(logit);
        float chance = -1;
        GetParam().score(request, &campaign, &key, 1, &chance);
        EXPECT_TRUE(chance >= 0 && chance <= 1) << chance;
    }
}

INSTANTIATE_TEST_SUITE_P(Variants, Score, testing::ValuesIn(variants()),
                         [](const auto& variant) { return variant.param.name; });

TEST(Library, TakesTheBestVariantThisProcessorHas) {
    std::string best;
    for (const Variant& variant : variants()) {
        best = variant.runs_here ? variant.name : best;
    }
    EXPECT_EQ(adscore_level(), best);
    EXPECT_EQ(adscore_version(), ADSCORE_VERSION);
}

TEST(Library, ScoresThroughTheInterfaceForOtherLanguages) {
    const float weight = 0.25F;
    const adscore_request request = {&weight, &weight, 0, 0, -1.25F, 1, 2, 3};
    const std::int32_t campaign = 9;
    const std::int32_t key = 8;
    float chance = 0;
    adscore_score(&request, &campaign, &key, 1, &chance);
    EXPECT_FLOAT_EQ(chance, 0.5F);
}

}  // namespace
}  // namespace adscore
