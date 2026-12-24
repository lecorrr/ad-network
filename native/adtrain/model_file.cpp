#include "model_file.hpp"

#include <fcntl.h>
#include <unistd.h>

#include <array>
#include <cerrno>
#include <cstring>
#include <string>
#include <system_error>

namespace adtrain {
namespace {

constexpr std::array<std::uint32_t, 256> crc_table() {
    std::array<std::uint32_t, 256> table{};
    for (std::uint32_t i = 0; i < 256; i++) {
        std::uint32_t crc = i;
        for (int bit = 0; bit < 8; bit++) {
            crc = (crc >> 1) ^ ((crc & 1) != 0 ? 0x82F63B78U : 0U);
        }
        table[i] = crc;
    }
    return table;
}

constexpr std::array<std::uint32_t, 256> kCrcTable = crc_table();
constexpr std::size_t kChecksumAt = 60;

template <class T>
void put(std::vector<std::byte>& bytes, std::size_t at, T value) {
    std::memcpy(bytes.data() + at, &value, sizeof(T));
}

[[noreturn]] void fail(const std::string& what, const std::filesystem::path& path) {
    throw std::system_error(errno, std::generic_category(), what + " " + path.string());
}

}  // namespace

std::uint32_t crc32c(std::span<const std::byte> bytes, std::uint32_t so_far) {
    std::uint32_t crc = ~so_far;
    for (const std::byte byte : bytes) {
        crc = (crc >> 8) ^ kCrcTable[(crc ^ static_cast<std::uint32_t>(byte)) & 0xFF];
    }
    return ~crc;
}

std::vector<std::byte> model_bytes(const Ftrl& model, std::int64_t number, std::int64_t views) {
    const std::vector<float> weights = model.weights();
    std::vector<std::byte> bytes(kHeaderBytes + weights.size() * sizeof(float));
    std::memcpy(bytes.data(), "ADCM", 4);
    put<std::uint32_t>(bytes, 4, 1);
    put<std::int32_t>(bytes, 8, model.settings().shared_bits);
    put<std::int32_t>(bytes, 12, model.settings().campaign_bits);
    put<std::int32_t>(bytes, 16, model.settings().pair_bits);
    put<float>(bytes, 20, static_cast<float>(model.bias()));
    put<float>(bytes, 24, static_cast<float>(model.settings().pair_limit));
    put<std::int64_t>(bytes, 32, number);
    put<std::int64_t>(bytes, 40, views);
    std::memcpy(bytes.data() + kHeaderBytes, weights.data(), weights.size() * sizeof(float));
    const std::span<const std::byte> all(bytes);
    put<std::uint32_t>(bytes, kChecksumAt, crc32c(all.subspan(kHeaderBytes), crc32c(all.first(kChecksumAt))));
    return bytes;
}

void write_whole(const std::filesystem::path& target, std::span<const std::byte> bytes) {
    std::filesystem::path beside = target;
    beside += ".part";
    const int file = open(beside.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (file < 0) {
        fail("cannot create", beside);
    }
    while (!bytes.empty()) {
        const ssize_t written = write(file, bytes.data(), bytes.size());
        if (written < 0 && errno == EINTR) {
            continue;
        }
        if (written <= 0) {
            const int error = errno;
            close(file);
            errno = error;
            fail("cannot write", beside);
        }
        bytes = bytes.subspan(static_cast<std::size_t>(written));
    }
    // Without this, a power cut after the rename could leave an empty file under the final name.
    if (fsync(file) != 0 || close(file) != 0) {
        fail("cannot write", beside);
    }
    std::filesystem::rename(beside, target);
}

}  // namespace adtrain
