/* SPDX-License-Identifier: MIT
 * Fixed Hoshino hop for two owner-operated private endpoints, POSIX.
 * No registration, DNS, dynamic destinations, request logs or TLS termination.
 * Run unprivileged on a trusted network. Only the configured initiator can connect.
 */
#define _POSIX_C_SOURCE 200809L
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static struct sockaddr_in target;
static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static int active;

static int private_ip(const char *text, struct in_addr *ip) {
    if (inet_pton(AF_INET, text, ip) != 1) return 0;
    unsigned int value = ntohl(ip->s_addr);
    return (value >> 24) == 127 || (value >> 24) == 10 ||
           (value >> 20) == 0xac1 || (value >> 16) == 0xc0a8 ||
           (value >> 22) == 0x191;
}

static int nonblock(int fd) {
    int flags = fcntl(fd, F_GETFL);
    return flags < 0 ? -1 : fcntl(fd, F_SETFL, flags | O_NONBLOCK);
}

static int open_worker(int fd) {
    if (nonblock(fd) != 0) return -1;
    if (connect(fd, (struct sockaddr *)&target, sizeof(target)) == 0) return 0;
    if (errno != EINPROGRESS) return -1;
    struct pollfd p = {.fd=fd, .events=POLLOUT};
    if (poll(&p, 1, 5000) != 1) return -1;
    int err = 0;
    socklen_t size = sizeof(err);
    return getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &size) == 0 && err == 0 ? 0 : -1;
}

struct flow {
    size_t start, end;
    int eof;
    unsigned char data[32768];
};

static void forward(int a, int b) {
    struct pollfd p[2] = {{.fd=a}, {.fd=b}};
    struct flow state[2] = {0};
    while (!state[0].eof || !state[1].eof) {
        for (int i = 0; i < 2; ++i) {
            p[i].events = 0;
            if (!state[i].eof && !state[i].end) p[i].events |= POLLIN;
            if (state[i^1].end) p[i].events |= POLLOUT;
        }
        /* Allows a long render even if its progress is not streamed. */
        int n = poll(p, 2, 3660000);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return;
        for (int i = 0; i < 2; ++i) {
            struct flow *source = &state[i];
            struct flow *sink = &state[i^1];
            if (p[i].revents & (POLLERR | POLLNVAL)) return;
            if (p[i].revents & POLLOUT && sink->end) {
                ssize_t written = write(p[i].fd, sink->data + sink->start, sink->end - sink->start);
                if (written < 0 && (errno == EINTR || errno == EAGAIN)) continue;
                if (written <= 0) return;
                sink->start += (size_t)written;
                if (sink->start == sink->end) sink->start = sink->end = 0;
            }
            if (p[i].revents & (POLLIN | POLLHUP) && !source->end && !source->eof) {
                ssize_t size = read(p[i].fd, source->data, sizeof(source->data));
                if (size < 0 && (errno == EINTR || errno == EAGAIN)) continue;
                if (size < 0) return;
                if (!size) {
                    source->eof = 1;
                    shutdown(p[i^1].fd, SHUT_WR);
                } else source->end = (size_t)size;
            }
            if ((p[i].revents & POLLHUP) && source->eof) return;
        }
    }
}

static void *serve(void *arg) {
    int client = *(int *)arg;
    free(arg);
    int worker = socket(AF_INET, SOCK_STREAM, 0);
    if (worker >= 0 && nonblock(client) == 0 && open_worker(worker) == 0)
        forward(client, worker);
    if (worker >= 0) close(worker);
    close(client);
    pthread_mutex_lock(&mutex);
    --active;
    pthread_mutex_unlock(&mutex);
    return NULL;
}

int main(int argc, char **argv) {
    struct sockaddr_in local = {.sin_family=AF_INET, .sin_port=htons(17734)};
    struct in_addr owner;
    if (argc != 5 || !private_ip(argv[1], &local.sin_addr) || !private_ip(argv[2], &owner) ||
        !private_ip(argv[3], &target.sin_addr) || (strcmp(argv[4],"worker") && strcmp(argv[4],"handset"))) {
        fprintf(stderr, "用法  hoshino-relay 本机私网IPv4 主手机私网IPv4 目标私网IPv4 worker或handset\n");
        return 2;
    }
    target.sin_family = AF_INET;
    target.sin_port = htons(!strcmp(argv[4],"worker") ? 17732 : 17733);
    signal(SIGPIPE, SIG_IGN);
    int fd = socket(AF_INET, SOCK_STREAM, 0), one = 1;
    if (fd < 0) return 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    if (bind(fd,(struct sockaddr *)&local,sizeof(local)) || listen(fd,12)) return 1;
    puts("私有中继已就绪 17734");
    fflush(stdout);
    for (;;) {
        struct sockaddr_in from;
        socklen_t len = sizeof(from);
        int c = accept(fd, (struct sockaddr *)&from, &len);
        if (c < 0) { if (errno == EINTR) continue; return 1; }
        if (from.sin_addr.s_addr != owner.s_addr) { close(c); continue; }
        pthread_mutex_lock(&mutex);
        int *arg = active < 12 ? malloc(sizeof(int)) : NULL;
        if (arg) {
            *arg = c;
            pthread_t tid;
            ++active;
            if (!pthread_create(&tid, NULL, serve, arg)) pthread_detach(tid);
            else { --active; free(arg); close(c); }
        } else close(c);
        pthread_mutex_unlock(&mutex);
    }
}
