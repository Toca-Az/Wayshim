#ifndef WAYSHIM_CONSUMER_SOCKET_UTILS_H
#define WAYSHIM_CONSUMER_SOCKET_UTILS_H

#include <stdbool.h>
#include <stddef.h>

int send_all(int fd, const void *buf, size_t len);
int open_unix_listener(const char *path, int sock_type, const char *log_tag);
bool is_peer_uid_allowed(int fd);

#endif /* WAYSHIM_CONSUMER_SOCKET_UTILS_H */
