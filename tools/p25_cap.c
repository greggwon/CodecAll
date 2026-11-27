/*
 * p25_cap.c - receive-only capture from a P25 reflector: registers with
 * poll packets and records every packet the reflector sends, for testing
 * against real IMBE traffic. It never sends voice records.
 *
 *   p25_cap [-t seconds] [-o out.p25c] CALLSIGN HOST[:PORT]
 *
 * Reflector protocol (UDP, port 41000 by default; docs/ROADMAP.md 26):
 *   client -> reflector  0xF0 + callsign(10)                  every 5 s
 *                        0xF1 + callsign(10)                  on exit
 *   reflector -> client  0xF0 ...                             poll reply
 *                        0x62-0x73 voice records (IMBE u0-u7 in 11
 *                        bytes); 0x65 bytes 1-3 talkgroup, 0x66 bytes 1-3
 *                        source radio ID
 *                        0x80                                 end of call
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

static int g_sock;
static volatile sig_atomic_t g_stop;

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static void send_tag(uint8_t tag, const char *call10)
{
    uint8_t b[11];
    b[0] = tag;
    memcpy(b + 1, call10, 10);
    if (send(g_sock, b, sizeof(b), 0) < 0)
        perror("send");
}

static unsigned id24(const uint8_t *b)
{
    return (unsigned)b[1] << 16 | (unsigned)b[2] << 8 | b[3];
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
    unsigned lastsrc = 0, tg = 0;
    const char *port = "41000";
    double dur = 600, t0, last_tx, last_rx;
    long n_poll = 0, n_data = 0, n_calls = 0;
    int i;
    char *colon;
    FILE *out;
    struct addrinfo hints, *ai;

    for (i = 1; i < argc - 2; i++) {
        if (!strcmp(argv[i], "-t"))
            dur = atof(argv[++i]);
        else if (!strcmp(argv[i], "-o"))
            snprintf(outpath, sizeof(outpath), "%s", argv[++i]);
        else
            break;
    }
    if (i != argc - 2) {
        fprintf(stderr, "usage: p25_cap [-t sec] [-o out.p25c] CALLSIGN HOST[:PORT]\n");
        return 2;
    }
    snprintf(call, sizeof(call), "%-10.10s", argv[i]);
    snprintf(host, sizeof(host), "%s", argv[i + 1]);
    if ((colon = strchr(host, ':')) != NULL) {
        *colon = 0;
        port = colon + 1;
    }
    if (!outpath[0]) {
        char ts[32];
        time_t t = time(NULL);
        strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", localtime(&t));
        snprintf(outpath, sizeof(outpath), "refs/p25/p25-%s.p25c", ts);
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

    fprintf(stderr, "p25_cap: %s:%s as %.10s, %.0f s -> %s\n", host, port, call,
            dur, outpath);
    t0 = last_rx = last_tx = now_s();
    send_tag(0xF0, call);

    while (!g_stop && now_s() - t0 < dur) {
        uint8_t b[512];
        ssize_t n = recv(g_sock, b, sizeof(b), 0);
        double t = now_s();

        if (t - last_tx >= 5.0) {
            send_tag(0xF0, call);
            last_tx = t;
        }
        if (t - last_rx > 30.0) {
            fprintf(stderr, "p25_cap: no reply for 30 s, giving up\n");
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
        if (b[0] == 0xF0) {
            if (!n_poll++)
                fprintf(stderr, "p25_cap: linked (%d-byte poll reply)\n", (int)n);
        } else if (b[0] >= 0x62 && b[0] <= 0x73) {
            n_data++;
            if (b[0] == 0x65 && n >= 4)
                tg = id24(b);
            if (b[0] == 0x66 && n >= 4 && id24(b) != lastsrc) {
                lastsrc = id24(b);
                n_calls++;
                fprintf(stderr, "  [%7.1f s] source %u -> TG %u\n", t - t0, lastsrc, tg);
            }
        } else if (b[0] == 0x80) {
            lastsrc = 0;
        }
    }
    send_tag(0xF1, call);
    fclose(out);
    fprintf(stderr, "p25_cap: %ld transmissions, %ld voice records, %ld polls\n",
            n_calls, n_data, n_poll);
    return 0;
}
