#pragma once

#include <string>
#include <vector>

namespace linuxmobile {

enum class AccelMode {
    AUTO = 0,
    TCG = 1,
    KVM = 2
};

enum class DisplayDevice {
    VIRTIO_GPU_PCI = 0,
    RAMFB = 1
};

struct VmLaunchConfig {
    std::string qemu_binary_path;
    std::string firmware_path;        // QEMU_EFI.fd (AAVMF)
    std::string disk_image_path;      // Main qcow2 or raw disk image
    std::string seed_iso_path;        // Optional cloud-init cidata ISO
    std::string shared_dir_path;      // Optional host shared folder
    std::string qmp_socket_path;      // Unix domain socket for QMP
    std::string serial_log_path;      // Guest serial console log
    std::string kernel_path;          // Optional direct kernel boot
    std::string initrd_path;          // Optional initrd
    std::string kernel_cmdline;       // Optional append cmdline
    std::string disk_format = "qcow2"; // "qcow2" or "raw"
    int ram_mb = 1536;
    int cpu_cores = 4;
    int tb_size_mb = 256;
    int vnc_port = 5901;              // 127.0.0.1:<vnc_port> (display = port - 5900)
    int ssh_host_port = 2222;         // hostfwd 127.0.0.1:2222 -> guest:22
    int display_width = 1024;
    int display_height = 768;
    AccelMode accel_mode = AccelMode::AUTO;
    DisplayDevice display_device = DisplayDevice::VIRTIO_GPU_PCI;
    bool use_9p_sharing = true;
    bool enable_network = true;
    bool enable_virtio_rng = true;
    bool enable_usb_tablet = true;
    bool enable_rtc_localtime = false;
    bool kvm_available = false;
};

struct BuildArgsResult {
    bool ok = false;
    std::string error;
    std::string effective_accel; // "kvm" or "tcg"
    std::vector<std::string> args;
};

BuildArgsResult build_qemu_aarch64_args(const VmLaunchConfig& config);

} // namespace linuxmobile
