#pragma once

#include <string>

namespace linuxmobile {

// Sends a single QMP command over a Unix domain socket and returns raw JSON response.
// Handles the QMP greeting and sends {"execute":"qmp_capabilities"} first.
std::string qmp_send_command(const std::string& socket_path,
                             const std::string& execute_cmd,
                             int timeout_ms = 2000);

// Pure helpers for unit testing
std::string format_qmp_command(const std::string& execute_cmd);
bool qmp_response_is_ok(const std::string& response_json);
std::string qmp_extract_status(const std::string& response_json);

} // namespace linuxmobile
