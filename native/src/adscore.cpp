#include "adscore/adscore.h"

#include "score.hpp"

namespace {

struct Variant {
    const char* name;
    adscore::ScoreFunction* score;
};

Variant best_for_this_processor() noexcept {
#ifdef ADSCORE_X86
    __builtin_cpu_init();
    if (adscore::has_avx2()) {
        return {"avx2", adscore::score_avx2};
    }
#endif
    return {"scalar", adscore::score_scalar};
}

const Variant variant = best_for_this_processor();

}  // namespace

int32_t adscore_version(void) {
    return ADSCORE_VERSION;
}

const char* adscore_level(void) {
    return variant.name;
}

void adscore_score(const adscore_request* request, const int32_t* campaigns, const int32_t* keyword_keys, int32_t count,
                   float* chances) {
    variant.score(*request, campaigns, keyword_keys, count, chances);
}
