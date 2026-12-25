#include "qmp_client.h"

#include <cerrno>
#include <cstring>
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

namespace linuxmobile {

namespace {

bool write_all(int fd, const std::string& data) {
    size_t sent = 0;
    while (sent < data.size()) {
        ssize_t n = send(fd, data.data() + sent, data.size() - sent, MSG_NOSIGNAL);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        sent += static_cast<size_t>(n);
    }
    return true;
}

std::string read_line_timeout(int fd, int timeout_ms) {
    std::string buf;
    char ch = 0;
    while (buf.size() < 65536) {
        struct pollfd pfd {};
        pfd.fd = fd;
        pfd.events = POLLIN;
        int pr = poll(&pfd, 1, timeout_ms);
        if (pr <= 0) {
            break;
        }
        ssize_t n = recv(fd, &ch, 1, 0);
        if (n <= 0) {
            break;
        }
        buf.push_back(ch);
        if (ch == '\n') {
            break;
        }
    }
    return buf;
}

} // namespace

std::string format_qmp_command(const std::string& execute_cmd) {
    return "{\"execute\": \"" + execute_cmd + "\"}\r\n";
}

bool qmp_response_is_ok(const std::string& response_json) {
    return response_json.find("\"return\"") != std::string::npos &&
           response_json.find("\"error\"") == std::string::npos;
}

std::string qmp_extract_status(const std::string& response_json) {
    const std::string key = "\"status\":";
    auto pos = response_json.find(key);
    if (pos == std::string::npos) {
        return "";
    }
    pos += key.size();
    auto q1 = response_json.find('"', pos);
    if (q1 == std::string::npos) {
        return "";
    }
    auto q2 = response_json.find('"', q1 + 1);
    if (q2 == std::string::npos) {
        return "";
    }
    return response_json.substr(q1 + 1, q2 - q1 - 1);
}

std::string qmp_send_command(const std::string& socket_path,
                             const std::string& execute_cmd,
                             int timeout_ms) {
    if (socket_path.empty() || socket_path.size() >= sizeof(sockaddr_un::sun_path)) {
        return "{\"error\":\"Invalid QMP socket path\"}";
    }

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        return std::string("{\"error\":\"socket failed: ") + std::strerror(errno) + "\"}";
    }

    struct sockaddr_un addr {};
    addr.sun_family = AF_UNIX;
    std::strncpy(addr.sun_path, socket_path.c_str(), sizeof(addr.sun_path) - 1);

    if (connect(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
        std::string err = std::strerror(errno);
        close(fd);
        return "{\"error\":\"connect failed: " + err + "\"}";
    }

    // Consume QMP greeting banner
    (void)read_line_timeout(fd, timeout_ms);

    // Negotiate capabilities
    if (!write_all(fd, format_qmp_command("qmp_capabilities"))) {
        close(fd);
        return "{\"error\":\"Failed sending qmp_capabilities\"}";
    }
    std::string cap_resp = read_line_timeout(fd, timeout_ms);
    if (!qmp_response_is_ok(cap_resp)) {
        close(fd);
        return cap_resp.empty() ? "{\"error\":\"No response to qmp_capabilities\"}" : cap_resp;
    }

    // Send target command
    if (!write_all(fd, format_qmp_command(execute_cmd))) {
        close(fd);
        return "{\"error\":\"Failed sending QMP command\"}";
    }

    // Read lines until we get return/error (skipping async events)
    std::string resp;
    for (int i = 0; i < 8; ++i) {
        resp = read_line_timeout(fd, timeout_ms);
        if (resp.empty()) break;
        if (resp.find("\"event\"") == std::string::npos) break;
    }

    close(fd);
    return resp.empty() ? "{\"error\":\"Empty QMP response\"}" : resp;
}

} // namespace linuxmobile
