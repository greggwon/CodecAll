/*
 * nxdn_cap.c - receive-only capture from an NXDN reflector: registers with
 * poll packets and records every packet the reflector sends, for testing
 * against real AMBE+2 traffic. It never sends voice (NXDND).
 *
 *   nxdn_cap [-t seconds] [-o out.nxc] CALLSIGN TALKGROUP HOST[:PORT]
 *
 * Reflector protocol (UDP, port 41400 by default):
 *   client -> reflector  "NXDNP" + callsign(10) + talkgroup(2, BE)  every 5 s
 *                        "NXDNU" + callsign(10) + talkgroup(2)      on exit
 *   reflector -> client  "NXDNP" ...                                poll reply
 *                        "NXDND" + source(2) + destination(2) + flags(1)
 *                        + 33 bytes of NXDN frame                   43 bytes
 *
 * Output: records of uint64 microseconds since start, uint16 length (both
 * little-endian), then the raw datagram.
 */
#include <errno.h>
#include <netdb.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#define NXDN_PKT 43

static int g_sock;
static volatile sig_atomic_t g_stop;

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static unsigned g_tg;

static void send_tag(const char *tag, const char *call10)
{
    uint8_t b[17];
    memcpy(b, tag, 5);
    memcpy(b + 5, call10, 10);
    b[15] = (uint8_t)(g_tg >> 8);
    b[16] = (uint8_t)g_tg;
    if (send(g_sock, b, sizeof(b), 0) < 0)
        perror("send");
}

static double now_s(void)
{
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return tv.tv_sec + tv.tv_usec * 1e-6;
}

int main(int argc, char **argv)
{
    char call[11], host[256], outpath[512] = "";
    unsigned lastsrc = 0;
    const char *port = "41400";
    double dur = 600, t0, last_tx, last_rx;
    long n_poll = 0, n_data = 0, n_calls = 0;
    int i;
    char *colon;
    FILE *out;
    struct addrinfo hints, *ai;

    for (i = 1; i < argc - 3; i++) {
        if (!strcmp(argv[i], "-t"))
            dur = atof(argv[++i]);
        else if (!strcmp(argv[i], "-o"))
            snprintf(outpath, sizeof(outpath), "%s", argv[++i]);
        else
            break;
    }
    if (i != argc - 3) {
        fprintf(stderr, "usage: nxdn_cap [-t sec] [-o out.nxc] CALLSIGN TALKGROUP HOST[:PORT]\n");
        return 2;
    }
    snprintf(call, sizeof(call), "%-10.10s", argv[i]);
    g_tg = (unsigned)strtoul(argv[i + 1], NULL, 10);
    snprintf(host, sizeof(host), "%s", argv[i + 2]);
    if ((colon = strchr(host, ':')) != NULL) {
        *colon = 0;
        port = colon + 1;
    }
    if (!outpath[0]) {
        char ts[32];
        time_t t = time(NULL);
        strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", localtime(&t));
        snprintf(outpath, sizeof(outpath), "refs/nxdn/tg%u-%s.nxc", g_tg, ts);
    }
    out = fopen(outpath, "wb");
    if (!out) {
        perror(outpath);
        return 1;
    }

    memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_DGRAM;
    if (getaddrinfo(host, port, &hints, &ai)) {
        fprintf(stderr, "cannot resolve %s\n", host);
        return 1;
    }
    g_sock = socket(ai->ai_family, ai->ai_socktype, ai->ai_protocol);
    if (g_sock < 0 || connect(g_sock, ai->ai_addr, ai->ai_addrlen) < 0) {
        perror("connect");
        return 1;
    }
    freeaddrinfo(ai);
    {
        struct timeval tv = {1, 0};
        setsockopt(g_sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    }
    signal(SIGINT, on_signal);
    signal(SIGTERM, on_signal);

    fprintf(stderr, "nxdn_cap: %s:%s as %.10s, %.0f s -> %s\n", host, port, call,
            dur, outpath);
    t0 = last_rx = last_tx = now_s();
    send_tag("NXDNP", call);

    while (!g_stop && now_s() - t0 < dur) {
        uint8_t b[512];
        ssize_t n = recv(g_sock, b, sizeof(b), 0);
        double t = now_s();

        if (t - last_tx >= 5.0) {
            send_tag("NXDNP", call);
            last_tx = t;
        }
        if (t - last_rx > 30.0) {
            fprintf(stderr, "nxdn_cap: no reply for 30 s, giving up\n");
            break;
        }
        if (n < 0) {
            if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)
                perror("recv");
            continue;
        }
        last_rx = t;
        {
            uint64_t us = (uint64_t)((t - t0) * 1e6);
            uint8_t rec[10];
            int k;
            for (k = 0; k < 8; k++)
                rec[k] = (uint8_t)(us >> (8 * k));
            rec[8] = (uint8_t)n;
            rec[9] = (uint8_t)(n >> 8);
            fwrite(rec, 1, 10, out);
            fwrite(b, 1, (size_t)n, out);
        }
        if (n >= 5 && !memcmp(b, "NXDNP", 5)) {
            if (!n_poll++)
                fprintf(stderr, "nxdn_cap: linked (%d-byte poll reply)\n", (int)n);
        } else if (n >= 5 && !memcmp(b, "NXDND", 5)) {
            unsigned src = (unsigned)b[5] << 8 | b[6];
            n_data++;
            if (n != NXDN_PKT && n_data == 1)
                fprintf(stderr, "nxdn_cap: note: %d-byte data packets\n", (int)n);
            if (src != lastsrc) {
                lastsrc = src;
                n_calls++;
                fprintf(stderr, "  [%7.1f s] source %u -> TG %u, flags %02x\n",
                        t - t0, src, (unsigned)b[7] << 8 | b[8], b[9]);
            }
        }
    }
    send_tag("NXDNU", call);
    fclose(out);
    fprintf(stderr, "nxdn_cap: %ld transmissions, %ld voice/data packets, %ld polls\n",
            n_calls, n_data, n_poll);
    return 0;
}
