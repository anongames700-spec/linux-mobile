#pragma once

#include <cstdint>
#include <string>

namespace linuxmobile {

struct DeviceCapabilities {
    std::string arch;
    std::string soc_hint;
    int cpu_cores = 0;
    int64_t total_ram_mb = 0;
    int64_t available_ram_mb = 0;
    int64_t free_storage_mb = 0;
    int page_size_bytes = 4096;
    bool kvm_device_exists = false;
    bool kvm_accessible = false;
    int kvm_api_version = 0;
    std::string kvm_reason;
    bool is_arm64 = false;
    int recommended_ram_mb = 1024;
    int max_safe_ram_mb = 1536;
    int recommended_cpu_cores = 2;
    int recommended_tb_size_mb = 128;
};

DeviceCapabilities probe_device_capabilities(const std::string& storage_path);

// Pure helper for deterministic recommendations & unit testing
void compute_resource_recommendations(DeviceCapabilities& caps);

// Read thermal zone temperature in milli-Celsius if available, else -1
int read_max_thermal_millic();

} // namespace linuxmobile
