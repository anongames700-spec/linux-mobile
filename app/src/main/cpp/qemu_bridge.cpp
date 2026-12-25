#include <jni.h>
#include <android/log.h>

#include "capability_probe.h"
#include "process_stats.h"
#include "qemu_args_builder.h"
#include "qmp_client.h"

#include <atomic>
#include <cerrno>
#include <csignal>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

#define LOG_TAG "LinuxMobileNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using namespace linuxmobile;

std::mutex g_vm_mutex;
std::atomic<int> g_qemu_pid{-1};
std::string g_active_qmp_socket;
std::string g_active_disk_path;
std::string g_last_error;
std::mutex g_log_mutex;
std::vector<std::string> g_log_ring;
constexpr size_t kMaxLogLines = 500;

void append_log(const std::string& line) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    g_log_ring.push_back(line);
    if (g_log_ring.size() > kMaxLogLines) {
        g_log_ring.erase(g_log_ring.begin());
    }
}

std::string jstring_to_std(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::string escape_json(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 16);
    for (char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

void start_output_reader(int read_fd, int pid) {
    std::thread([read_fd, pid]() {
        char buf[1024];
        std::string partial;
        while (true) {
            ssize_t n = read(read_fd, buf, sizeof(buf) - 1);
            if (n <= 0) break;
            buf[n] = '\0';
            partial += buf;
            size_t pos = 0;
            while ((pos = partial.find('\n')) != std::string::npos) {
                std::string line = partial.substr(0, pos);
                partial.erase(0, pos + 1);
                if (!line.empty()) {
                    LOGI("[QEMU %d] %s", pid, line.c_str());
                    append_log("[QEMU] " + line);
                }
            }
        }
        if (!partial.empty()) {
            append_log("[QEMU] " + partial);
        }
        close(read_fd);

        int status = 0;
        waitpid(pid, &status, 0);
        if (WIFEXITED(status)) {
            int code = WEXITSTATUS(status);
            LOGI("QEMU exited with status %d", code);
            append_log("[SYS] QEMU exited with code " + std::to_string(code));
        } else if (WIFSIGNALED(status)) {
            int sig = WTERMSIG(status);
            LOGI("QEMU killed by signal %d", sig);
            append_log("[SYS] QEMU terminated by signal " + std::to_string(sig));
        }

        int expected = pid;
        g_qemu_pid.compare_exchange_strong(expected, -1);
    }).detach();
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeDetectCapabilities(
    JNIEnv* env, jobject /* thiz */, jstring storage_path_j) {
    std::string storage_path = jstring_to_std(env, storage_path_j);
    DeviceCapabilities caps = probe_device_capabilities(storage_path);

    std::ostringstream json;
    json << "{"
         << "\"arch\":\"" << escape_json(caps.arch) << "\","
         << "\"socHint\":\"" << escape_json(caps.soc_hint) << "\","
         << "\"cpuCores\":" << caps.cpu_cores << ","
         << "\"totalRamMb\":" << caps.total_ram_mb << ","
         << "\"availableRamMb\":" << caps.available_ram_mb << ","
         << "\"freeStorageMb\":" << caps.free_storage_mb << ","
         << "\"pageSizeBytes\":" << caps.page_size_bytes << ","
         << "\"kvmDeviceExists\":" << (caps.kvm_device_exists ? "true" : "false") << ","
         << "\"kvmAccessible\":" << (caps.kvm_accessible ? "true" : "false") << ","
         << "\"kvmApiVersion\":" << caps.kvm_api_version << ","
         << "\"kvmReason\":\"" << escape_json(caps.kvm_reason) << "\","
         << "\"isArm64\":" << (caps.is_arm64 ? "true" : "false") << ","
         << "\"recommendedRamMb\":" << caps.recommended_ram_mb << ","
         << "\"maxSafeRamMb\":" << caps.max_safe_ram_mb << ","
         << "\"recommendedCpuCores\":" << caps.recommended_cpu_cores << ","
         << "\"recommendedTbSizeMb\":" << caps.recommended_tb_size_mb
         << "}";
    return env->NewStringUTF(json.str().c_str());
}

JNIEXPORT jint JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeStartVm(
    JNIEnv* env,
    jobject /* thiz */,
    jstring qemu_bin_j,
    jstring native_lib_dir_j,
    jstring firmware_path_j,
    jstring disk_path_j,
    jstring disk_format_j,
    jstring seed_iso_j,
    jstring shared_dir_j,
    jstring qmp_socket_j,
    jstring serial_log_j,
    jint ram_mb,
    jint cpu_cores,
    jint tb_size_mb,
    jint vnc_port,
    jint ssh_host_port,
    jint width,
    jint height,
    jint accel_mode,
    jboolean use_9p,
    jboolean enable_network) {

    std::lock_guard<std::mutex> lock(g_vm_mutex);
    int existing = g_qemu_pid.load();
    if (existing > 0 && is_process_alive(existing)) {
        g_last_error = "VM is already running (PID " + std::to_string(existing) + ")";
        return -1;
    }

    std::string qemu_bin = jstring_to_std(env, qemu_bin_j);
    std::string native_lib_dir = jstring_to_std(env, native_lib_dir_j);

    if (access(qemu_bin.c_str(), X_OK) != 0) {
        g_last_error = "QEMU binary missing or not executable: " + qemu_bin +
                       " (" + std::strerror(errno) + ")";
        append_log("[ERROR] " + g_last_error);
        return -2;
    }

    DeviceCapabilities caps = probe_device_capabilities("");

    VmLaunchConfig cfg;
    cfg.qemu_binary_path = qemu_bin;
    cfg.firmware_path = jstring_to_std(env, firmware_path_j);
    cfg.disk_image_path = jstring_to_std(env, disk_path_j);
    cfg.disk_format = jstring_to_std(env, disk_format_j);
    if (cfg.disk_format.empty()) cfg.disk_format = "qcow2";
    cfg.seed_iso_path = jstring_to_std(env, seed_iso_j);
    cfg.shared_dir_path = jstring_to_std(env, shared_dir_j);
    cfg.qmp_socket_path = jstring_to_std(env, qmp_socket_j);
    cfg.serial_log_path = jstring_to_std(env, serial_log_j);
    cfg.ram_mb = ram_mb;
    cfg.cpu_cores = cpu_cores;
    cfg.tb_size_mb = tb_size_mb;
    cfg.vnc_port = vnc_port;
    cfg.ssh_host_port = ssh_host_port;
    cfg.display_width = width > 0 ? width : 1024;
    cfg.display_height = height > 0 ? height : 768;
    cfg.accel_mode = static_cast<AccelMode>(accel_mode);
    cfg.use_9p_sharing = (use_9p == JNI_TRUE);
    cfg.enable_network = (enable_network == JNI_TRUE);
    cfg.kvm_available = caps.kvm_accessible;

    // Remove stale QMP socket before launching
    if (!cfg.qmp_socket_path.empty()) {
        unlink(cfg.qmp_socket_path.c_str());
    }

    BuildArgsResult built = build_qemu_aarch64_args(cfg);
    if (!built.ok) {
        g_last_error = built.error;
        append_log("[ERROR] " + g_last_error);
        return -3;
    }

    std::ostringstream cmdline;
    for (size_t i = 0; i < built.args.size(); ++i) {
        if (i > 0) cmdline << ' ';
        cmdline << built.args[i];
    }
    append_log("[SYS] Launching QEMU (" + built.effective_accel + "): " + cmdline.str());
    LOGI("Launching QEMU (%s): %s", built.effective_accel.c_str(), cmdline.str().c_str());

    int pipefd[2];
    if (pipe(pipefd) != 0) {
        g_last_error = std::string("pipe() failed: ") + std::strerror(errno);
        append_log("[ERROR] " + g_last_error);
        return -4;
    }

    pid_t pid = fork();
    if (pid < 0) {
        g_last_error = std::string("fork() failed: ") + std::strerror(errno);
        append_log("[ERROR] " + g_last_error);
        close(pipefd[0]);
        close(pipefd[1]);
        return -5;
    }

    if (pid == 0) {
        // Child process: redirect stdout & stderr into pipe
        close(pipefd[0]);
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        close(pipefd[1]);

        if (!native_lib_dir.empty()) {
            setenv("LD_LIBRARY_PATH", native_lib_dir.c_str(), 1);
        }

        // Prevent child from stalling on stdin
        int devnull = open("/dev/null", O_RDONLY);
        if (devnull >= 0) {
            dup2(devnull, STDIN_FILENO);
            close(devnull);
        }

        std::vector<char*> argv;
        argv.reserve(built.args.size() + 1);
        for (auto& s : built.args) {
            argv.push_back(const_cast<char*>(s.c_str()));
        }
        argv.push_back(nullptr);

        execve(qemu_bin.c_str(), argv.data(), environ);
        const char* prefix = "execve failed: ";
        (void)write(STDERR_FILENO, prefix, std::strlen(prefix));
        const char* err = std::strerror(errno);
        (void)write(STDERR_FILENO, err, std::strlen(err));
        (void)write(STDERR_FILENO, "\n", 1);
        _exit(127);
    }

    // Parent process
    close(pipefd[1]);
    g_qemu_pid.store(static_cast<int>(pid));
    g_active_qmp_socket = cfg.qmp_socket_path;
    g_active_disk_path = cfg.disk_image_path;
    g_last_error.clear();

    start_output_reader(pipefd[0], static_cast<int>(pid));
    return static_cast<jint>(pid);
}

JNIEXPORT jboolean JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeStopVm(
    JNIEnv* /* env */, jobject /* thiz */, jboolean force_kill) {
    int pid = g_qemu_pid.load();
    if (pid <= 0 || !is_process_alive(pid)) {
        g_qemu_pid.store(-1);
        return JNI_TRUE;
    }

    std::string qmp_sock;
    {
        std::lock_guard<std::mutex> lock(g_vm_mutex);
        qmp_sock = g_active_qmp_socket;
    }

    if (force_kill == JNI_FALSE) {
        if (!qmp_sock.empty()) {
            std::string resp = qmp_send_command(qmp_sock, "system_powerdown", 1500);
            append_log("[QMP] system_powerdown -> " + resp);
        } else {
            kill(pid, SIGTERM);
        }
        return JNI_TRUE;
    }

    // Force stop: try QMP quit first, then SIGTERM, then SIGKILL
    if (!qmp_sock.empty()) {
        (void)qmp_send_command(qmp_sock, "quit", 500);
    }
    kill(pid, SIGTERM);
    for (int i = 0; i < 20; ++i) {
        if (!is_process_alive(pid)) {
            g_qemu_pid.store(-1);
            return JNI_TRUE;
        }
        usleep(100000); // 100 ms
    }
    kill(pid, SIGKILL);
    g_qemu_pid.store(-1);
    append_log("[SYS] Forced SIGKILL on QEMU PID " + std::to_string(pid));
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeSendQmpCommand(
    JNIEnv* env, jobject /* thiz */, jstring socket_path_j, jstring command_j) {
    std::string socket_path = jstring_to_std(env, socket_path_j);
    if (socket_path.empty()) {
        std::lock_guard<std::mutex> lock(g_vm_mutex);
        socket_path = g_active_qmp_socket;
    }
    std::string command = jstring_to_std(env, command_j);
    std::string resp = qmp_send_command(socket_path, command, 2000);
    return env->NewStringUTF(resp.c_str());
}

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeGetVmStats(
    JNIEnv* env, jobject /* thiz */, jint pid_override, jstring disk_path_j) {
    int pid = (pid_override > 0) ? pid_override : g_qemu_pid.load();
    std::string disk_path = jstring_to_std(env, disk_path_j);
    if (disk_path.empty()) {
        std::lock_guard<std::mutex> lock(g_vm_mutex);
        disk_path = g_active_disk_path;
    }

    ProcessStats st = read_process_stats(pid, disk_path);
    std::ostringstream json;
    json << "{"
         << "\"alive\":" << (st.alive ? "true" : "false") << ","
         << "\"pid\":" << st.pid << ","
         << "\"rssMb\":" << st.rss_mb << ","
         << "\"cpuJiffies\":" << st.cpu_jiffies << ","
         << "\"diskAllocatedMb\":" << st.disk_allocated_mb << ","
         << "\"diskVirtualMb\":" << st.disk_virtual_mb << ","
         << "\"thermalMilliC\":" << st.thermal_millic
         << "}";
    return env->NewStringUTF(json.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeInspectDiskImage(
    JNIEnv* env, jobject /* thiz */, jstring disk_path_j) {
    std::string disk_path = jstring_to_std(env, disk_path_j);
    DiskImageInfo info = inspect_disk_image(disk_path);

    std::ostringstream json;
    json << "{"
         << "\"exists\":" << (info.exists ? "true" : "false") << ","
         << "\"format\":\"" << escape_json(info.format) << "\","
         << "\"fileSizeBytes\":" << info.file_size_bytes << ","
         << "\"virtualSizeBytes\":" << info.virtual_size_bytes << ","
         << "\"qcow2Version\":" << info.qcow2_version << ","
         << "\"valid\":" << (info.valid ? "true" : "false")
         << "}";
    return env->NewStringUTF(json.str().c_str());
}

JNIEXPORT jint JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeRunQemuImg(
    JNIEnv* env,
    jobject /* thiz */,
    jstring qemu_img_bin_j,
    jstring native_lib_dir_j,
    jobjectArray args_j) {
    std::string qemu_img = jstring_to_std(env, qemu_img_bin_j);
    std::string native_lib_dir = jstring_to_std(env, native_lib_dir_j);

    if (access(qemu_img.c_str(), X_OK) != 0) {
        g_last_error = "qemu-img binary missing or not executable: " + qemu_img;
        return -2;
    }

    jsize len = args_j ? env->GetArrayLength(args_j) : 0;
    std::vector<std::string> args;
    args.push_back(qemu_img);
    for (jsize i = 0; i < len; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(args_j, i));
        args.push_back(jstring_to_std(env, item));
        env->DeleteLocalRef(item);
    }

    pid_t pid = fork();
    if (pid < 0) {
        return -3;
    }
    if (pid == 0) {
        if (!native_lib_dir.empty()) {
            setenv("LD_LIBRARY_PATH", native_lib_dir.c_str(), 1);
        }
        std::vector<char*> argv;
        argv.reserve(args.size() + 1);
        for (auto& s : args) {
            argv.push_back(const_cast<char*>(s.c_str()));
        }
        argv.push_back(nullptr);
        execve(qemu_img.c_str(), argv.data(), environ);
        _exit(127);
    }

    int status = 0;
    waitpid(pid, &status, 0);
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    return -1;
}

JNIEXPORT jboolean JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeIsPidAlive(
    JNIEnv* /* env */, jobject /* thiz */, jint pid) {
    return is_process_alive(pid) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeGetLastError(
    JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_vm_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT jstring JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeDrainLogs(
    JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_ring.empty()) {
        return env->NewStringUTF("");
    }
    std::ostringstream out;
    for (const auto& line : g_log_ring) {
        out << line << '\n';
    }
    g_log_ring.clear();
    return env->NewStringUTF(out.str().c_str());
}

JNIEXPORT void JNICALL
Java_org_linuxmobile_core_vm_NativeVmBridge_nativeAttachPid(
    JNIEnv* env, jobject /* thiz */, jint pid, jstring qmp_sock_j, jstring disk_path_j) {
    std::lock_guard<std::mutex> lock(g_vm_mutex);
    if (is_process_alive(pid)) {
        g_qemu_pid.store(pid);
        g_active_qmp_socket = jstring_to_std(env, qmp_sock_j);
        g_active_disk_path = jstring_to_std(env, disk_path_j);
    }
}

} // extern "C"
