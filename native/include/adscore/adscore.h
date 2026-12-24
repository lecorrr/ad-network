/*
 * The click model's formula in C++, for a caller in another language. The Java side is NativeClickModel.
 *
 * The library keeps nothing between calls and owns no memory. The caller reads the model file, checks it and passes
 * pointers into it, so there is nothing to free and nothing that could be freed too early.
 */
#ifndef ADSCORE_H
#define ADSCORE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ADSCORE_API __attribute__((visibility("default")))

/* Grows when anything below changes. A caller that expects another number must not go on. */
#define ADSCORE_VERSION 1

/* What the campaigns of one request have in common. */
typedef struct adscore_request {
    const float *campaign_weights;
    const float *pair_weights;
    uint32_t campaign_mask; /* size of the table - 1; the size is a power of two */
    uint32_t pair_mask;
    float shared_logit;
    uint32_t slot_key;
    uint32_t country_key;
    uint32_t device_key;
} adscore_request;

ADSCORE_API int32_t adscore_version(void);

/* The instructions that will be used here: "avx2" or "scalar". */
ADSCORE_API const char *adscore_level(void);

/* Writes the chance of a click for each of count campaigns. keyword_keys[i] belongs to campaigns[i]. */
ADSCORE_API void adscore_score(const adscore_request *request, const int32_t *campaigns, const int32_t *keyword_keys,
                               int32_t count, float *chances);

#ifdef __cplusplus
}
#endif

#endif
