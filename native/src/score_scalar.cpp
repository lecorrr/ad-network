// The formula as it is written down, for processors without AVX2 and as the measure for the fast variant.
#include <cmath>

#include "adscore/features.hpp"
#include "score.hpp"

namespace adscore {

void score_scalar(const adscore_request& request, const std::int32_t* campaigns, const std::int32_t* keyword_keys,
                  std::int32_t count, float* chances) {
    const auto pair = [&request](std::uint32_t campaign, std::uint32_t key) {
        return request.pair_weights[cross(campaign, key) & request.pair_mask];
    };
    for (std::int32_t i = 0; i < count; i++) {
        const auto campaign = static_cast<std::uint32_t>(campaigns[i]);
        const float logit = request.shared_logit + request.campaign_weights[mix(campaign) & request.campaign_mask] +
                            pair(campaign, request.slot_key) + pair(campaign, request.country_key) +
                            pair(campaign, request.device_key) +
                            pair(campaign, static_cast<std::uint32_t>(keyword_keys[i]));
        chances[i] = 1.0F / (1.0F + std::exp(-logit));
    }
}

}  // namespace adscore
