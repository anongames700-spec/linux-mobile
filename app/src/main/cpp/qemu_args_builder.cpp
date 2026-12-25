#include "qemu_args_builder.h"

#include <sstream>

namespace linuxmobile {

BuildArgsResult build_qemu_aarch64_args(const VmLaunchConfig& config) {
    BuildArgsResult result;

    if (config.qemu_binary_path.empty()) {
        result.error = "QEMU binary path is empty";
        return result;
    }
    if (config.disk_image_path.empty()) {
        result.error = "Virtual disk image path is empty";
        return result;
    }
    if (config.kernel_path.empty() && config.firmware_path.empty()) {
        result.error = "Either UEFI firmware (QEMU_EFI.fd) or direct kernel must be provided";
        return result;
    }
    if (config.ram_mb < 256 || config.ram_mb > 16384) {
        result.error = "RAM allocation out of safe bounds (256-16384 MB)";
        return result;
    }
    if (config.cpu_cores < 1 || config.cpu_cores > 16) {
        result.error = "CPU core count out of bounds (1-16)";
        return result;
    }
    if (config.vnc_port < 5900 || config.vnc_port > 5999) {
        result.error = "VNC port must be in range 5900-5999";
        return result;
    }

    bool use_kvm = false;
    if (config.accel_mode == AccelMode::KVM) {
        if (!config.kvm_available) {
            result.error = "KVM requested but /dev/kvm is not accessible on this device";
            return result;
        }
        use_kvm = true;
    } else if (config.accel_mode == AccelMode::AUTO) {
        use_kvm = config.kvm_available;
    }
    result.effective_accel = use_kvm ? "kvm" : "tcg";

    auto& a = result.args;
    a.push_back(config.qemu_binary_path);

    // Machine & acceleration
    a.push_back("-machine");
    if (use_kvm) {
        a.push_back("virt,gic-version=host");
        a.push_back("-accel");
        a.push_back("kvm");
        a.push_back("-cpu");
        a.push_back("host");
    } else {
        a.push_back("virt,gic-version=3");
        a.push_back("-accel");
        std::ostringstream tcg;
        tcg << "tcg,thread=multi,tb-size=" << (config.tb_size_mb >= 32 ? config.tb_size_mb : 128);
        a.push_back(tcg.str());
        a.push_back("-cpu");
        // cortex-a72 offers strong ARMv8 compatibility & better TCG speed than full 'max'
        a.push_back("cortex-a72");
    }

    // CPU & RAM
    a.push_back("-smp");
    a.push_back(std::to_string(config.cpu_cores));
    a.push_back("-m");
    a.push_back(std::to_string(config.ram_mb));

    // Firmware or direct kernel
    if (!config.firmware_path.empty()) {
        a.push_back("-bios");
        a.push_back(config.firmware_path);
    }
    if (!config.kernel_path.empty()) {
        a.push_back("-kernel");
        a.push_back(config.kernel_path);
        if (!config.initrd_path.empty()) {
            a.push_back("-initrd");
            a.push_back(config.initrd_path);
        }
        if (!config.kernel_cmdline.empty()) {
            a.push_back("-append");
            a.push_back(config.kernel_cmdline);
        }
    }

    // Disable default bloat
    a.push_back("-nodefaults");
    a.push_back("-no-reboot");
    a.push_back("-rtc");
    a.push_back(config.enable_rtc_localtime ? "base=localtime" : "base=utc");

    // Primary persistent VirtIO disk with write-safety options
    a.push_back("-drive");
    std::ostringstream drive;
    drive << "if=none,id=hd0,file=" << config.disk_image_path
          << ",format=" << (config.disk_format == "raw" ? "raw" : "qcow2")
          << ",cache=writeback,aio=threads,discard=unmap,detect-zeroes=unmap";
    a.push_back(drive.str());
    a.push_back("-device");
    a.push_back("virtio-blk-pci,drive=hd0,bootindex=1");

    // Optional cloud-init seed ISO (read-only)
    if (!config.seed_iso_path.empty()) {
        a.push_back("-drive");
        a.push_back("if=none,id=cidata,file=" + config.seed_iso_path + ",format=raw,readonly=on");
        a.push_back("-device");
        a.push_back("virtio-blk-pci,drive=cidata");
    }

    // VirtIO RNG for fast entropy inside guest Linux
    if (config.enable_virtio_rng) {
        a.push_back("-device");
        a.push_back("virtio-rng-pci");
    }

    // VirtIO balloon for dynamic RAM pressure visibility
    a.push_back("-device");
    a.push_back("virtio-balloon-pci");

    // Networking: unprivileged SLIRP user networking (no Root needed)
    if (config.enable_network) {
        a.push_back("-netdev");
        std::ostringstream net;
        net << "user,id=net0,ipv4=on,dns=10.0.2.3";
        if (config.ssh_host_port >= 1024 && config.ssh_host_port <= 65535) {
            net << ",hostfwd=tcp:127.0.0.1:" << config.ssh_host_port << "-:22";
        }
        a.push_back(net.str());
        a.push_back("-device");
        a.push_back("virtio-net-pci,netdev=net0");
    }

    // Shared folder between Android and Linux
    if (!config.shared_dir_path.empty()) {
        if (config.use_9p_sharing) {
            a.push_back("-virtfs");
            a.push_back("local,path=" + config.shared_dir_path +
                        ",mount_tag=android_shared,security_model=none,id=shared0");
        } else {
            // Fallback VVFAT drive (single-writer warning shown in UI)
            a.push_back("-drive");
            a.push_back("if=none,id=sharedvvfat,file=fat:rw:" + config.shared_dir_path +
                        ",format=raw");
            a.push_back("-device");
            a.push_back("virtio-blk-pci,drive=sharedvvfat");
        }
    }

    // Display & built-in VNC server (no external VNC app required)
    if (config.display_device == DisplayDevice::VIRTIO_GPU_PCI) {
        std::ostringstream gpu;
        gpu << "virtio-gpu-pci,xres=" << config.display_width
            << ",yres=" << config.display_height;
        a.push_back("-device");
        a.push_back(gpu.str());
    } else {
        a.push_back("-device");
        a.push_back("ramfb");
    }

    a.push_back("-display");
    int display_num = config.vnc_port - 5900;
    a.push_back("vnc=127.0.0.1:" + std::to_string(display_num));

    // USB input (absolute pointer avoids cursor drift in VNC touch mode)
    a.push_back("-device");
    a.push_back("qemu-xhci,id=xhci");
    a.push_back("-device");
    a.push_back("usb-kbd");
    if (config.enable_usb_tablet) {
        a.push_back("-device");
        a.push_back("usb-tablet");
    } else {
        a.push_back("-device");
        a.push_back("usb-mouse");
    }

    // Serial console logging for real boot diagnostics
    if (!config.serial_log_path.empty()) {
        a.push_back("-chardev");
        a.push_back("file,id=serial0,path=" + config.serial_log_path + ",append=on");
        a.push_back("-serial");
        a.push_back("chardev:serial0");
    } else {
        a.push_back("-serial");
        a.push_back("none");
    }

    // QMP JSON monitor over Unix domain socket
    if (!config.qmp_socket_path.empty()) {
        a.push_back("-qmp");
        a.push_back("unix:" + config.qmp_socket_path + ",server=on,wait=off");
    }

    result.ok = true;
    return result;
}

} // namespace linuxmobile
