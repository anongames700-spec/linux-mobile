#pragma once

#include <cstdint>
#include <string>

namespace linuxmobile {

struct ProcessStats {
    bool alive = false;
    int pid = -1;
    int64_t rss_mb = 0;
    uint64_t cpu_jiffies = 0; // utime + stime
    int64_t disk_allocated_mb = 0;
    int64_t disk_virtual_mb = 0;
    int thermal_millic = -1;
};

struct DiskImageInfo {
    bool exists = false;
    std::string format; // "qcow2", "raw", "iso", "unknown"
    uint64_t file_size_bytes = 0;
    uint64_t virtual_size_bytes = 0;
    int qcow2_version = 0;
    bool valid = false;
};

bool is_process_alive(int pid);
ProcessStats read_process_stats(int pid, const std::string& disk_path);
DiskImageInfo inspect_disk_image(const std::string& path);

} // namespace linuxmobile
