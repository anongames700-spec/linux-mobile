#include "capability_probe.h"
#include "process_stats.h"
#include "qemu_args_builder.h"
#include "qmp_client.h"

#include <algorithm>
#include <cassert>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <string>
#include <sys/socket.h>
#include <sys/un.h>
#include <thread>
#include <unistd.h>
#include <vector>

using namespace linuxmobile;

static bool contains_arg(const std::vector<std::string>& args, const std::string& target) {
    return std::find(args.begin(), args.end(), target) != args.end();
}

static void test_capability_probe_live() {
    auto caps = probe_device_capabilities("/");
    assert(caps.cpu_cores >= 1);
    assert(caps.total_ram_mb > 256);
    assert(caps.free_storage_mb > 100);
    assert(caps.recommended_ram_mb >= 512);
    assert(caps.recommended_ram_mb <= caps.max_safe_ram_mb);
    assert(caps.recommended_cpu_cores >= 1 && caps.recommended_cpu_cores <= caps.cpu_cores);
    std::cout << "[PASS] live capability probe: arch=" << caps.arch
              << " cores=" << caps.cpu_cores
              << " ram=" << caps.total_ram_mb << "MB"
              << " recRam=" << caps.recommended_ram_mb << "MB"
              << " maxSafe=" << caps.max_safe_ram_mb << "MB"
              << " kvm=" << (caps.kvm_accessible ? "yes" : "no") << "\n";
}

static void test_begonia_and_low_ram_profiles() {
    // Redmi Note 8 Pro (Begonia) 6GB / 8-core typical state (~3.2GB free RAM)
    DeviceCapabilities begonia;
    begonia.cpu_cores = 8;
    begonia.total_ram_mb = 5800;
    begonia.available_ram_mb = 3200;
    compute_resource_recommendations(begonia);
    assert(begonia.recommended_ram_mb == 1536);
    assert(begonia.recommended_cpu_cores == 4);
    assert(begonia.recommended_tb_size_mb == 256);
    assert(begonia.max_safe_ram_mb <= 2304);

    // Low-RAM 3GB / 4-core phone
    DeviceCapabilities low;
    low.cpu_cores = 4;
    low.total_ram_mb = 3072;
    low.available_ram_mb = 1200;
    compute_resource_recommendations(low);
    assert(low.recommended_ram_mb <= 768);
    assert(low.recommended_cpu_cores == 2);
    assert(low.recommended_tb_size_mb == 128);
    std::cout << "[PASS] Begonia 6GB & low-RAM resource clamping\n";
}

static void test_qemu_args_tcg_and_kvm() {
    VmLaunchConfig cfg;
    cfg.qemu_binary_path = "/data/app/lib/arm64/libqemu_system_aarch64.so";
    cfg.firmware_path = "/data/user/0/org.linuxmobile/files/firmware/QEMU_EFI.fd";
    cfg.disk_image_path = "/data/user/0/org.linuxmobile/files/disks/ubuntu.qcow2";
    cfg.seed_iso_path = "/data/user/0/org.linuxmobile/files/disks/seed.iso";
    cfg.shared_dir_path = "/data/user/0/org.linuxmobile/files/shared";
    cfg.qmp_socket_path = "/data/user/0/org.linuxmobile/cache/qmp.sock";
    cfg.serial_log_path = "/data/user/0/org.linuxmobile/files/logs/serial.log";
    cfg.ram_mb = 1536;
    cfg.cpu_cores = 4;
    cfg.tb_size_mb = 256;
    cfg.vnc_port = 5901;
    cfg.ssh_host_port = 2222;
    cfg.accel_mode = AccelMode::AUTO;
    cfg.kvm_available = false;
    cfg.use_9p_sharing = true;
    cfg.enable_network = true;

    auto tcg = build_qemu_aarch64_args(cfg);
    assert(tcg.ok);
    assert(tcg.effective_accel == "tcg");
    assert(contains_arg(tcg.args, "tcg,thread=multi,tb-size=256"));
    assert(contains_arg(tcg.args, "cortex-a72"));
    assert(contains_arg(tcg.args, "virtio-blk-pci,drive=hd0,bootindex=1"));
    assert(contains_arg(tcg.args, "virtio-net-pci,netdev=net0"));
    assert(contains_arg(tcg.args, "vnc=127.0.0.1:1"));
    assert(contains_arg(tcg.args, "-virtfs"));
    assert(contains_arg(tcg.args, "unix:/data/user/0/org.linuxmobile/cache/qmp.sock,server=on,wait=off"));

    // KVM forced when unavailable MUST fail honestly
    cfg.accel_mode = AccelMode::KVM;
    auto kvm_fail = build_qemu_aarch64_args(cfg);
    assert(!kvm_fail.ok);

    // KVM enabled when available MUST select -accel kvm and -cpu host
    cfg.kvm_available = true;
    auto kvm_ok = build_qemu_aarch64_args(cfg);
    assert(kvm_ok.ok);
    assert(kvm_ok.effective_accel == "kvm");
    assert(contains_arg(kvm_ok.args, "kvm"));
    assert(contains_arg(kvm_ok.args, "host"));

    // VVFAT fallback
    cfg.use_9p_sharing = false;
    auto vvfat = build_qemu_aarch64_args(cfg);
    assert(vvfat.ok);
    assert(!contains_arg(vvfat.args, "-virtfs"));

    // Validation bounds
    cfg.ram_mb = 64;
    assert(!build_qemu_aarch64_args(cfg).ok);
    cfg.ram_mb = 1536;
    cfg.vnc_port = 80;
    assert(!build_qemu_aarch64_args(cfg).ok);
    cfg.vnc_port = 5901;
    cfg.disk_image_path.clear();
    assert(!build_qemu_aarch64_args(cfg).ok);

    std::cout << "[PASS] QEMU AArch64 TCG/KVM/VirtIO/SLIRP/9p/VVFAT argument builder\n";
}

static void test_qmp_helpers_and_live_socket() {
    assert(format_qmp_command("query-status") == "{\"execute\": \"query-status\"}\r\n");
    assert(qmp_response_is_ok("{\"return\": {\"running\": true, \"status\": \"running\"}}"));
    assert(!qmp_response_is_ok("{\"error\": {\"class\": \"GenericError\"}}"));
    assert(qmp_extract_status("{\"return\": {\"status\": \"paused\"}}") == "paused");

    // Live Unix domain socket mock QMP server test
    const std::string sock_path = "/tmp/linuxmobile_qmp_test.sock";
    unlink(sock_path.c_str());

    int srv = socket(AF_UNIX, SOCK_STREAM, 0);
    assert(srv >= 0);
    struct sockaddr_un addr {};
    addr.sun_family = AF_UNIX;
    std::strncpy(addr.sun_path, sock_path.c_str(), sizeof(addr.sun_path) - 1);
    assert(bind(srv, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) == 0);
    assert(listen(srv, 1) == 0);

    std::thread server([srv]() {
        int client = accept(srv, nullptr, nullptr);
        if (client >= 0) {
            const char* greeting = "{\"QMP\": {\"version\": {}, \"capabilities\": []}}\r\n";
            (void)send(client, greeting, std::strlen(greeting), 0);
            char buf[512] = {};
            (void)recv(client, buf, sizeof(buf) - 1, 0); // qmp_capabilities
            const char* ok = "{\"return\": {}}\r\n";
            (void)send(client, ok, std::strlen(ok), 0);
            (void)recv(client, buf, sizeof(buf) - 1, 0); // query-status
            const char* evt = "{\"event\": \"RESUME\"}\r\n";
            (void)send(client, evt, std::strlen(evt), 0);
            const char* status = "{\"return\": {\"running\": true, \"status\": \"running\"}}\r\n";
            (void)send(client, status, std::strlen(status), 0);
            close(client);
        }
        close(srv);
    });

    std::string resp = qmp_send_command(sock_path, "query-status", 1500);
    server.join();
    unlink(sock_path.c_str());

    assert(qmp_response_is_ok(resp));
    assert(qmp_extract_status(resp) == "running");
    std::cout << "[PASS] QMP JSON protocol & live Unix-socket handshake/event-skipping\n";
}

static void test_process_stats_and_disk_inspection() {
    // Live self telemetry
    auto self_stats = read_process_stats(getpid(), "");
    assert(self_stats.alive);
    assert(self_stats.rss_mb >= 0);

    // Fake QCOW2 v3 header (virtual size = 16 GiB)
    const std::string qcow_path = "/tmp/lm_test_disk.qcow2";
    {
        std::vector<unsigned char> hdr(64, 0);
        hdr[0] = 'Q'; hdr[1] = 'F'; hdr[2] = 'I'; hdr[3] = 0xFB;
        hdr[4] = 0; hdr[5] = 0; hdr[6] = 0; hdr[7] = 3; // version 3
        uint64_t vsize = 16ULL * 1024ULL * 1024ULL * 1024ULL;
        for (int i = 0; i < 8; ++i) {
            hdr[24 + i] = static_cast<unsigned char>((vsize >> (56 - i * 8)) & 0xFF);
        }
        std::ofstream f(qcow_path, std::ios::binary);
        f.write(reinterpret_cast<const char*>(hdr.data()), static_cast<std::streamsize>(hdr.size()));
    }
    auto qinfo = inspect_disk_image(qcow_path);
    unlink(qcow_path.c_str());
    assert(qinfo.exists && qinfo.valid);
    assert(qinfo.format == "qcow2");
    assert(qinfo.qcow2_version == 3);
    assert(qinfo.virtual_size_bytes == 16ULL * 1024ULL * 1024ULL * 1024ULL);

    // Fake ISO-9660 header
    const std::string iso_path = "/tmp/lm_test_seed.iso";
    {
        std::vector<char> data(36864, 0);
        std::memcpy(&data[32769], "CD001", 5);
        std::ofstream f(iso_path, std::ios::binary);
        f.write(data.data(), static_cast<std::streamsize>(data.size()));
    }
    auto iinfo = inspect_disk_image(iso_path);
    unlink(iso_path.c_str());
    assert(iinfo.exists && iinfo.valid);
    assert(iinfo.format == "iso");

    std::cout << "[PASS] /proc telemetry & QCOW2 v3 / ISO-9660 disk header inspection\n";
}

int main() {
    test_capability_probe_live();
    test_begonia_and_low_ram_profiles();
    test_qemu_args_tcg_and_kvm();
    test_qmp_helpers_and_live_socket();
    test_process_stats_and_disk_inspection();
    std::cout << "ALL NATIVE CORE TESTS PASSED!\n";
    return 0;
}
