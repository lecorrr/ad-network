#include "adscore/features.hpp"

#include <gtest/gtest.h>

namespace adscore {

// ClickModelTest in ad-engine has the same numbers. They come from neither side: they were computed apart, in Python.
TEST(Features, AreWhereTheServerLooksForThem) {
    EXPECT_EQ(mix(0), 0U);
    EXPECT_EQ(mix(1), 0x514E28B7U);
    EXPECT_EQ(mix(0xFFFFFFFF), 0x81F16F39U);
    EXPECT_EQ(key(kSlot, 31), 0xAE87B3C3U);
    EXPECT_EQ(keyword_key(0x0123'4567'89AB'CDEFU), 0xED3349CAU);
    EXPECT_EQ(cross(1234, 0xAE87B3C3U), 0xDA22FAECU);
}

TEST(Features, KnowACountryByItsTwoCapitalLetters) {
    EXPECT_EQ(country_code('A', 'A'), 0U);
    EXPECT_EQ(country_code('U', 'A'), 20U * 26);
    EXPECT_EQ(country_code('Z', 'Z'), 26U * 26 - 1);
    EXPECT_EQ(country_code('u', 'a'), kUnknownCountry);
    EXPECT_EQ(country_code('?', 'A'), kUnknownCountry);
}

}  // namespace adscore
