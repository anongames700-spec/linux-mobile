#include "capability_probe.h"

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <sstream>
#include <sys/ioctl.h>
#include <sys/statvfs.h>
#include <sys/utsname.h>
#include <unistd.h>

#if defined(__linux__)
#include <linux/kvm.h>
#endif

namespace linuxmobile {

namespace {

int64_t parse_meminfo_kb(const std::string& key) {
    std::ifstream file("/proc/meminfo");
    if (!file.is_open()) {
        return 0;
    }
    std::string line;
    while (std::getline(file, line)) {
        if (line.rfind(key, 0) == 0) {
            std::istringstream iss(line.substr(key.size()));
            int64_t value_kb = 0;
            iss >> value_kb;
            return value_kb;
        }
    }
    return 0;
}

std::string detect_soc_hint() {
    std::ifstream cpuinfo("/proc/cpuinfo");
    if (!cpuinfo.is_open()) {
        return "Unknown";
    }
    std::string line;
    while (std::getline(cpuinfo, line)) {
        if (line.find("Hardware") == 0 || line.find("model name") == 0) {
            auto pos = line.find(':');
            if (pos != std::string::npos) {
                std::string value = line.substr(pos + 1);
                auto first = value.find_first_not_of(" \t");
                if (first != std::string::npos) {
                    value = value.substr(first);
                }
                if (value.find("MT6785") != std::string::npos ||
                    value.find("Helio G90") != std::string::npos) {
                    return "MediaTek Helio G90T (MT6785 / Begonia)";
                }
                return value;
            }
        }
    }
    return "Generic ARM64/Linux";
}

void probe_kvm(DeviceCapabilities& caps) {
    caps.kvm_device_exists = (access("/dev/kvm", F_OK) == 0);
    if (!caps.kvm_device_exists) {
        caps.kvm_accessible = false;
        caps.kvm_reason = "/dev/kvm not present (stock kernel without KVM exposed)";
        return;
    }

    int fd = open("/dev/kvm", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        caps.kvm_accessible = false;
        caps.kvm_reason = std::string("Cannot open /dev/kvm: ") + std::strerror(errno) +
                          " (SELinux or permissions restrict KVM)";
        return;
    }

#if defined(__linux__) && defined(KVM_GET_API_VERSION)
    int api_version = ioctl(fd, KVM_GET_API_VERSION, 0);
    close(fd);
    if (api_version == KVM_API_VERSION) {
        caps.kvm_accessible = true;
        caps.kvm_api_version = api_version;
        caps.kvm_reason = "KVM hardware virtualization available";
    } else {
        caps.kvm_accessible = false;
        caps.kvm_api_version = api_version;
        caps.kvm_reason = "Unexpected KVM API version: " + std::to_string(api_version);
    }
#else
    close(fd);
    caps.kvm_accessible = false;
    caps.kvm_reason = "KVM headers unavailable in this build";
#endif
}

} // namespace

void compute_resource_recommendations(DeviceCapabilities& caps) {
    // Keep safe headroom for Android OS, SurfaceFlinger, and VNC UI
    int64_t reserve_mb = (caps.total_ram_mb >= 6144) ? 2048 :
                         (caps.total_ram_mb >= 4096) ? 1536 : 1024;

    int64_t by_total = std::max<int64_t>(512, caps.total_ram_mb - reserve_mb);
    int64_t by_avail = (caps.available_ram_mb > 0)
                           ? std::max<int64_t>(512, static_cast<int64_t>(caps.available_ram_mb * 0.70))
                           : by_total;

    int64_t max_safe = std::min(by_total, by_avail);
    // Align down to 128 MB increments, cap at 4096 MB on phones for stability
    max_safe = (max_safe / 128) * 128;
    max_safe = std::clamp<int64_t>(max_safe, 512, 4096);
    caps.max_safe_ram_mb = static_cast<int>(max_safe);

    // Choose practical default RAM target
    int64_t rec_ram = 1024;
    if (caps.total_ram_mb >= 7500) {
        rec_ram = 2048;
    } else if (caps.total_ram_mb >= 5500) {
        // Begonia 6GB typical sweet spot
        rec_ram = 1536;
    } else if (caps.total_ram_mb >= 3500) {
        rec_ram = 1024;
    } else {
        rec_ram = 768;
    }
    rec_ram = std::min(rec_ram, max_safe);
    caps.recommended_ram_mb = static_cast<int>((rec_ram / 128) * 128);
    if (caps.recommended_ram_mb < 512) {
        caps.recommended_ram_mb = 512;
    }

    // CPU cores: leave headroom for Android UI + VNC + thermal control
    if (caps.cpu_cores >= 8) {
        caps.recommended_cpu_cores = 4;
    } else if (caps.cpu_cores >= 6) {
        caps.recommended_cpu_cores = 3;
    } else if (caps.cpu_cores >= 4) {
        caps.recommended_cpu_cores = 2;
    } else {
        caps.recommended_cpu_cores = std::max(1, caps.cpu_cores);
    }

    // TCG translation block cache size
    caps.recommended_tb_size_mb = (caps.total_ram_mb >= 5500) ? 256 : 128;
}

DeviceCapabilities probe_device_capabilities(const std::string& storage_path) {
    DeviceCapabilities caps;

    struct utsname uts {};
    if (uname(&uts) == 0) {
        caps.arch = uts.machine;
        caps.is_arm64 = (caps.arch == "aarch64" || caps.arch == "arm64");
    }

    caps.soc_hint = detect_soc_hint();

    long cores = sysconf(_SC_NPROCESSORS_ONLN);
    caps.cpu_cores = (cores > 0) ? static_cast<int>(cores) : 1;

    long page_size = sysconf(_SC_PAGESIZE);
    caps.page_size_bytes = (page_size > 0) ? static_cast<int>(page_size) : 4096;

    int64_t total_kb = parse_meminfo_kb("MemTotal:");
    int64_t avail_kb = parse_meminfo_kb("MemAvailable:");
    if (total_kb <= 0) {
        long pages = sysconf(_SC_PHYS_PAGES);
        if (pages > 0 && page_size > 0) {
            total_kb = (static_cast<int64_t>(pages) * page_size) / 1024;
        }
    }
    caps.total_ram_mb = total_kb / 1024;
    caps.available_ram_mb = (avail_kb > 0) ? (avail_kb / 1024) : (caps.total_ram_mb / 2);

    if (!storage_path.empty()) {
        struct statvfs st {};
        if (statvfs(storage_path.c_str(), &st) == 0) {
            unsigned long long free_bytes =
                static_cast<unsigned long long>(st.f_bavail) *
                static_cast<unsigned long long>(st.f_frsize);
            caps.free_storage_mb = static_cast<int64_t>(free_bytes / (1024ULL * 1024ULL));
        }
    }

    probe_kvm(caps);
    compute_resource_recommendations(caps);
    return caps;
}

int read_max_thermal_millic() {
    const char* base = "/sys/class/thermal";
    DIR* dir = opendir(base);
    if (!dir) {
        return -1;
    }

    int max_temp = -1;
    struct dirent* entry = nullptr;
    while ((entry = readdir(dir)) != nullptr) {
        if (std::strncmp(entry->d_name, "thermal_zone", 12) != 0) {
            continue;
        }
        std::string temp_path = std::string(base) + "/" + entry->d_name + "/temp";
        std::ifstream f(temp_path);
        if (!f.is_open()) {
            continue;
        }
        int val = -1;
        f >> val;
        // Sanity check: ignore bogus values outside 0..120 C
        if (val > 1000 && val < 120000 && val > max_temp) {
            max_temp = val;
        }
    }
    closedir(dir);
    return max_temp;
}

} // namespace linuxmobile
