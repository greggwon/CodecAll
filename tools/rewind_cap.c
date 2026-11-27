/*
 * rewind_cap.c - receive-only BrandMeister "Rewind" (Simple External
 * Application) client: subscribes to one talk group and records every
 * packet it receives, for checking the 72-bit channel frame against real
 * traffic (docs/ROADMAP.md). It never transmits voice.
 *
 *   rewind_cap [-c conf] [-t seconds] [-o out.rwd] [-l] [-T] TALKGROUP
 *
 * conf (default ~/.config/vocals/brandmeister.conf), outside the repo:
 *   id=<your DMR ID>
 *   password=<SelfCare hotspot/Rewind password>
 *   host=3104.master.brandmeister.network
 * -l asks for "linear" frames (49-bit AMBE without FEC) instead of the
 * channel frames.
 * -T uses the Open DMR Terminal service (0x21, UDP 54006), which BrandMeister
 * still serves (the Simple External Application port is refused): no
 * configuration step, keep-alives every 5 s, voice header (LC) 0x0911,
 * audio 0x0920 (three 9-byte channel frames), terminator 0x0912.
 *
 * Protocol per BrandMeister's go-brandmeister/rewind package: UDP, 18-byte
 * little-endian header (sign "REWIND01", type, flags, sequence, length);
 * the challenge is answered with SHA-256(challenge || password).
 *
 * Output: a sequence of records, each
 *   uint64 microseconds since start, uint16 length, then the raw datagram
 * (all little-endian).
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

#define RW_SIGN        "REWIND01"
#define RW_HDR         18
#define RW_PORT        "54005"

#define T_KEEPALIVE    0x0000
#define T_CLOSE        0x0001
#define T_CHALLENGE    0x0002
#define T_AUTH         0x0003
#define T_REPORT       0x0100
#define T_CONFIG       0x0900
#define T_SUBSCRIBE    0x0901
#define T_DMRDATA      0x0910
#define T_DMRAUDIO     0x0920
#define T_EMBEDDED     0x0927
#define T_SUPERHEADER  0x0928
#define T_FAILURE      0x0929

#define SVC_SIMPLE_APP 0x20
#define SVC_TERMINAL   0x21
#define T_VOICEHDR     0x0911
#define T_VOICEEND     0x0912
#define OPT_SUPERHDR   1
#define OPT_LINEAR     2
#define GROUP_VOICE    7

#include "sha256.h"

/* ---- protocol --------------------------------------------------------- */

static int g_sock;
static uint32_t g_seq;
static int g_terminal;     /* -T: Open DMR Terminal */
static volatile sig_atomic_t g_stop;

static void put16(uint8_t *p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static void put32(uint8_t *p, uint32_t v)
{
    p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24;
}
static uint16_t get16(const uint8_t *p) { return p[0] | p[1] << 8; }
static uint32_t get32(const uint8_t *p)
{
    return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24;
}

static void send_pkt(uint16_t type, const void *data, uint16_t len)
{
    uint8_t b[RW_HDR + 128];
    memcpy(b, RW_SIGN, 8);
    put16(b + 8, type);
    put16(b + 10, 0);
    put32(b + 12, g_seq++);
    put16(b + 16, len);
    if (len)
        memcpy(b + RW_HDR, data, len);
    if (send(g_sock, b, RW_HDR + len, 0) < 0)
        perror("send");
}

static void send_keepalive(uint32_t id)
{
    uint8_t v[4 + 1 + 96];
    memset(v, 0, sizeof(v));
    put32(v, id);
    v[4] = g_terminal ? SVC_TERMINAL : SVC_SIMPLE_APP;
    snprintf((char *)v + 5, 96, "vocals rewind_cap (receive only)");
    send_pkt(T_KEEPALIVE, v, sizeof(v));
}

static void send_config(uint32_t opts)
{
    uint8_t v[4];
    put32(v, opts);
    send_pkt(T_CONFIG, v, 4);
}

static void send_subscribe(uint32_t tg)
{
    uint8_t v[8];
    put32(v, GROUP_VOICE);
    put32(v + 4, tg);
    send_pkt(T_SUBSCRIBE, v, 8);
}

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static int read_conf(const char *path, uint32_t *id, char *pw, size_t npw,
                     char *host, size_t nhost)
{
    char line[256];
    FILE *f = fopen(path, "r");
    if (!f)
        return 0;
    while (fgets(line, sizeof(line), f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "id=", 3))
            *id = (uint32_t)strtoul(line + 3, NULL, 10);
        else if (!strncmp(line, "password=", 9))
            snprintf(pw, npw, "%s", line + 9);
        else if (!strncmp(line, "host=", 5))
            snprintf(host, nhost, "%s", line + 5);
    }
    fclose(f);
    return *id && *pw && *host;
}

static double now_s(void)
{
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return tv.tv_sec + tv.tv_usec * 1e-6;
}

int main(int argc, char **argv)
{
    char confpath[512], pw[128] = "", host[256] = "", outpath[512] = "";
    uint32_t id = 0, tg, opts = OPT_SUPERHDR;
    double dur = 600, t0, last_ka = 0, last_rx;
    long counts[8] = {0};
    int i, authed = 0;
    FILE *out;
    struct addrinfo hints, *ai;
    const char *home = getenv("HOME");

    snprintf(confpath, sizeof(confpath), "%s/.config/vocals/brandmeister.conf",
             home ? home : ".");
    for (i = 1; i < argc - 1; i++) {
        if (!strcmp(argv[i], "-c"))
            snprintf(confpath, sizeof(confpath), "%s", argv[++i]);
        else if (!strcmp(argv[i], "-t"))
            dur = atof(argv[++i]);
        else if (!strcmp(argv[i], "-o"))
            snprintf(outpath, sizeof(outpath), "%s", argv[++i]);
        else if (!strcmp(argv[i], "-l"))
            opts |= OPT_LINEAR;
        else if (!strcmp(argv[i], "-T"))
            g_terminal = 1;
        else
            break;
    }
    if (i != argc - 1) {
        fprintf(stderr, "usage: rewind_cap [-c conf] [-t sec] [-o out.rwd] [-l] [-T] TALKGROUP\n");
        return 2;
    }
    tg = (uint32_t)strtoul(argv[i], NULL, 10);
    if (!sha256_selftest()) {
        fprintf(stderr, "sha256 self-test failed\n");
        return 1;
    }
    if (!read_conf(confpath, &id, pw, sizeof(pw), host, sizeof(host))) {
        fprintf(stderr, "need id=, password=, host= in %s\n", confpath);
        return 1;
    }
    if (!outpath[0]) {
        char ts[32];
        time_t t = time(NULL);
        strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", localtime(&t));
        snprintf(outpath, sizeof(outpath), "refs/dmr/tg%u-%s%s.rwd", tg, ts,
                 (opts & OPT_LINEAR) ? "-linear" : "");
    }
    out = fopen(outpath, "wb");
    if (!out) {
        perror(outpath);
        return 1;
    }

    memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_DGRAM;
    if (getaddrinfo(host, g_terminal ? "54006" : RW_PORT, &hints, &ai)) {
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

    fprintf(stderr, "rewind_cap: %s, DMR ID %u, TG %u, %.0f s -> %s\n", host, id,
            tg, dur, outpath);
    t0 = last_rx = now_s();
    send_keepalive(id);
    last_ka = t0;

    while (!g_stop && now_s() - t0 < dur) {
        uint8_t b[512];
        ssize_t n = recv(g_sock, b, sizeof(b), 0);
        double t = now_s();

        if (t - last_ka >= 5.0) {
            if (authed && !g_terminal)
                send_config(opts);
            else
                send_keepalive(id);
            last_ka = t;
        }
        if (t - last_rx > 15.0) {
            fprintf(stderr, "rewind_cap: no reply for 15 s, giving up\n");
            break;
        }
        if (n < 0) {
            if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)
                perror("recv");
            continue;
        }
        if (n < RW_HDR || memcmp(b, RW_SIGN, 8))
            continue;
        last_rx = t;
        {
            uint64_t us = (uint64_t)((t - t0) * 1e6);
            uint8_t rec[10];
            int k;
            for (k = 0; k < 8; k++)
                rec[k] = (uint8_t)(us >> (8 * k));
            put16(rec + 8, (uint16_t)n);
            fwrite(rec, 1, 10, out);
            fwrite(b, 1, (size_t)n, out);
        }
        switch (get16(b + 8)) {
        case T_CHALLENGE: {
            uint8_t m[256], d[32];
            size_t cl = (size_t)n - RW_HDR, pl = strlen(pw);
            if (cl + pl > sizeof(m))
                break;
            memcpy(m, b + RW_HDR, cl);
            memcpy(m + cl, pw, pl);
            sha256(m, cl + pl, d);
            send_pkt(T_AUTH, d, 32);
            authed = 0;
            counts[0]++;
            break;
        }
        case T_KEEPALIVE:
            if (!authed && g_terminal) {
                authed = 1;
                send_subscribe(tg);
            } else if (!authed)
                send_config(opts);
            break;
        case T_SUBSCRIBE:
            if (g_terminal && counts[6]++ == 0)
                fprintf(stderr, "rewind_cap: authenticated, subscribed to TG %u\n", tg);
            break;
        case T_VOICEHDR:
            /* LC: FLCO, FID, options, destination(3), source(3), CRC(3);
             * repeated 2-3 times per call. */
            if (n >= RW_HDR + 9 && !counts[7]) {
                const uint8_t *s = b + RW_HDR;
                counts[1]++;
                counts[7] = 1;
                fprintf(stderr, "  [%7.1f s] call from %u to %u\n", t - t0,
                        (unsigned)s[6] << 16 | s[7] << 8 | s[8],
                        (unsigned)s[3] << 16 | s[4] << 8 | s[5]);
            }
            break;
        case T_VOICEEND:
            counts[7] = 0;
            break;
        case T_CONFIG:
            if (!authed) {
                authed = 1;
                send_subscribe(tg);
                fprintf(stderr, "rewind_cap: authenticated, subscribed to TG %u\n", tg);
            }
            break;
        case T_SUPERHEADER:
            counts[1]++;
            if (n >= RW_HDR + 32) {
                const uint8_t *s = b + RW_HDR;
                fprintf(stderr, "  [%7.1f s] call from %u (%.10s) to %u\n",
                        t - t0, get32(s + 4), (const char *)s + 12, get32(s + 8));
            }
            break;
        case T_FAILURE:
            fprintf(stderr, "rewind_cap: server failure notice (%d bytes)\n", (int)n);
            counts[2]++;
            break;
        case T_CLOSE:
            fprintf(stderr, "rewind_cap: server closed the session\n");
            g_stop = 1;
            break;
        default: {
            uint16_t ty = get16(b + 8);
            if (ty >= T_DMRAUDIO && ty < T_EMBEDDED)
                counts[3]++;
            else if (ty >= T_DMRDATA && ty < T_DMRAUDIO)
                counts[4]++;
            else
                counts[5]++;
            break;
        }
        }
    }
    send_pkt(T_CLOSE, NULL, 0);
    fclose(out);
    fprintf(stderr, "rewind_cap: %ld calls, %ld audio packets, %ld data packets, "
            "%ld other, %ld failures\n", counts[1], counts[3], counts[4],
            counts[5], counts[2]);
    return 0;
}
