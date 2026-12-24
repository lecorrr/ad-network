// The file that carries a model to the ad servers. ModelWeights.java describes it byte by byte and reads it.
#pragma once

#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <span>
#include <vector>

#include "ftrl.hpp"

namespace adtrain {

inline constexpr std::size_t kHeaderBytes = 64;

std::vector<std::byte> model_bytes(const Ftrl& model, std::int64_t number, std::int64_t views);

// Writes beside the target and then renames, so a server that watches the file never sees half of it.
void write_whole(const std::filesystem::path& target, std::span<const std::byte> bytes);

// CRC-32C, the one that Java has as CRC32C. To go on with a sum, pass it as the second argument.
std::uint32_t crc32c(std::span<const std::byte> bytes, std::uint32_t so_far = 0);

}  // namespace adtrain
