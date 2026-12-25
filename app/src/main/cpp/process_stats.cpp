#include "process_stats.h"
#include "capability_probe.h"

#include <cerrno>
#include <csignal>
#include <cstring>
#include <fstream>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>

namespace linuxmobile {

namespace {

uint32_t read_be32(const unsigned char* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

uint64_t read_be64(const unsigned char* p) {
    return (static_cast<uint64_t>(read_be32(p)) << 32) |
           static_cast<uint64_t>(read_be32(p + 4));
}

} // namespace

bool is_process_alive(int pid) {
    if (pid <= 0) return false;
    if (kill(pid, 0) == 0) return true;
    return errno == EPERM;
}

ProcessStats read_process_stats(int pid, const std::string& disk_path) {
    ProcessStats stats;
    stats.pid = pid;
    stats.alive = is_process_alive(pid);
    stats.thermal_millic = read_max_thermal_millic();

    if (stats.alive) {
        // RSS from /proc/<pid>/status (VmRSS in kB)
        std::ifstream status_file("/proc/" + std::to_string(pid) + "/status");
        if (status_file.is_open()) {
            std::string line;
            while (std::getline(status_file, line)) {
                if (line.rfind("VmRSS:", 0) == 0) {
                    std::istringstream iss(line.substr(6));
                    int64_t rss_kb = 0;
                    iss >> rss_kb;
                    stats.rss_mb = rss_kb / 1024;
                    break;
                }
            }
        }

        // CPU time (utime + stime) from /proc/<pid>/stat
        std::ifstream stat_file("/proc/" + std::to_string(pid) + "/stat");
        if (stat_file.is_open()) {
            std::string line;
            std::getline(stat_file, line);
            auto close_paren = line.rfind(')');
            if (close_paren != std::string::npos && close_paren + 2 < line.size()) {
                std::istringstream iss(line.substr(close_paren + 2));
                std::string token;
                // Field 3 is state (index 0 here); utime is field 14 (index 11), stime is 15 (index 12)
                uint64_t utime = 0;
                uint64_t stime = 0;
                for (int idx = 0; idx <= 12; ++idx) {
                    if (!(iss >> token)) break;
                    if (idx == 11) utime = std::strtoull(token.c_str(), nullptr, 10);
                    if (idx == 12) stime = std::strtoull(token.c_str(), nullptr, 10);
                }
                stats.cpu_jiffies = utime + stime;
            }
        }
    }

    if (!disk_path.empty()) {
        DiskImageInfo info = inspect_disk_image(disk_path);
        if (info.exists) {
            stats.disk_allocated_mb = static_cast<int64_t>(info.file_size_bytes / (1024ULL * 1024ULL));
            stats.disk_virtual_mb = static_cast<int64_t>(info.virtual_size_bytes / (1024ULL * 1024ULL));
        }
    }

    return stats;
}

DiskImageInfo inspect_disk_image(const std::string& path) {
    DiskImageInfo info;
    struct stat st {};
    if (stat(path.c_str(), &st) != 0) {
        return info;
    }

    info.exists = true;
    // Actual allocated bytes on filesystem (handles sparse files accurately)
    info.file_size_bytes = static_cast<uint64_t>(st.st_blocks) * 512ULL;
    uint64_t logical_size = static_cast<uint64_t>(st.st_size);

    std::ifstream file(path, std::ios::binary);
    if (!file.is_open()) {
        info.format = "unknown";
        info.virtual_size_bytes = logical_size;
        return info;
    }

    unsigned char header[32] = {};
    file.read(reinterpret_cast<char*>(header), sizeof(header));
    std::streamsize bytes_read = file.gcount();

    // Check QCOW2 magic: "QFI\xfb"
    if (bytes_read >= 32 &&
        header[0] == 'Q' && header[1] == 'F' && header[2] == 'I' && header[3] == 0xFB) {
        info.format = "qcow2";
        info.qcow2_version = static_cast<int>(read_be32(header + 4));
        info.virtual_size_bytes = read_be64(header + 24);
        info.valid = (info.qcow2_version == 2 || info.qcow2_version == 3) &&
                     info.virtual_size_bytes > 0;
        return info;
    }

    // Check ISO-9660 signature at offset 32769 ("CD001")
    if (logical_size > 32775) {
        file.seekg(32769, std::ios::beg);
        char sig[5] = {};
        file.read(sig, 5);
        if (std::memcmp(sig, "CD001", 5) == 0) {
            info.format = "iso";
            info.virtual_size_bytes = logical_size;
            info.valid = true;
            return info;
        }
    }

    // Default to raw disk image
    info.format = "raw";
    info.virtual_size_bytes = logical_size;
    info.valid = logical_size >= 1024;
    return info;
}

} // namespace linuxmobile
