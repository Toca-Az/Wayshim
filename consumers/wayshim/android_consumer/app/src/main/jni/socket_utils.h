#ifndef WAYSHIM_CONSUMER_SOCKET_UTILS_H
#define WAYSHIM_CONSUMER_SOCKET_UTILS_H

#include <stdbool.h>
#include <stddef.h>
#include <string.h>
#include <sys/un.h>

int send_all(int fd, const void *buf, size_t len);
int open_unix_listener(const char *path, int sock_type, const char *log_tag);
bool is_peer_uid_allowed(int fd);

static inline bool is_valid_unix_socket_path(const char *path, size_t max_len)
{
    if (!path || path[0] != '/')
        return false;

    size_t sun_cap = sizeof(((struct sockaddr_un *)0)->sun_path);
    size_t cap = (max_len > 0 && max_len < sun_cap) ? max_len : sun_cap;
    size_t len = strlen(path);
    if (len <= 1 || len >= cap || path[len - 1] == '/')
        return false;

    const char *p = path;
    while (*p) {
        while (*p == '/')
            p++;
        if (*p == '\0')
            break;
        const char *seg = p;
        while (*p && *p != '/')
            p++;
        size_t seg_len = (size_t)(p - seg);
        if ((seg_len == 1 && seg[0] == '.') ||
            (seg_len == 2 && seg[0] == '.' && seg[1] == '.')) {
            return false;
        }
    }
    return true;
}

#endif /* WAYSHIM_CONSUMER_SOCKET_UTILS_H */
