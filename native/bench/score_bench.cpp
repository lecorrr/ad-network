// How long one campaign takes, for each variant and for tables that fit into the caches or do not.
#include <benchmark/benchmark.h>

#include <cstdint>
#include <random>
#include <vector>

#include "score.hpp"

namespace {

constexpr std::int32_t kBatch = 64;  // as many as the auction hands over at once

template <adscore::ScoreFunction* kScore>
void score(benchmark::State& state) {
    const auto pairs = std::size_t{1} << state.range(0);
    constexpr std::size_t kCampaigns = 1U << 16;
    std::mt19937 random(1);  // NOLINT(cert-msc32-c,cert-msc51-cpp): every run should measure the same
    std::uniform_real_distribution<float> weight(-0.25F, 0.25F);
    std::vector<float> campaign_weights(kCampaigns);
    std::vector<float> pair_weights(pairs);
    for (auto* table : {&campaign_weights, &pair_weights}) {
        for (float& w : *table) {
            w = weight(random);
        }
    }
    std::vector<std::int32_t> campaigns(kBatch * 1024);
    std::vector<std::int32_t> keys(campaigns.size());
    for (std::size_t i = 0; i < campaigns.size(); i++) {
        campaigns[i] = static_cast<std::int32_t>(random() % 100'000);
        keys[i] = static_cast<std::int32_t>(random() % 1'000);
    }
    const adscore_request request = {campaign_weights.data(),
                                     pair_weights.data(),
                                     kCampaigns - 1,
                                     static_cast<std::uint32_t>(pairs - 1),
                                     -4.0F,
                                     11,
                                     22,
                                     33};
    std::vector<float> chances(kBatch);
    std::size_t at = 0;
    for (auto _ : state) {
        kScore(request, campaigns.data() + at, keys.data() + at, kBatch, chances.data());
        benchmark::DoNotOptimize(chances.data());
        benchmark::ClobberMemory();
        at = (at + kBatch) % campaigns.size();
    }
    state.SetItemsProcessed(state.iterations() * kBatch);
}

}  // namespace

BENCHMARK_TEMPLATE(score, adscore::score_scalar)->Arg(12)->Arg(20)->Arg(24);
#ifdef ADSCORE_X86
BENCHMARK_TEMPLATE(score, adscore::score_avx2)->Arg(12)->Arg(20)->Arg(24);
#endif
