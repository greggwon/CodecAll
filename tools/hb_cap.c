/*
 * hb_cap.c - receive-only capture over the Homebrew/MMDVM hotspot protocol
 * (DL5DI/G4KLX/DG1HT, as spoken by BrandMeister masters): logs in like a
 * hotspot, asks for one static talk group, and records every packet it
 * receives, for checking the 72-bit channel frame against real traffic.
 * It never sends DMRD (voice or data) packets.
 *
 *   hb_cap [-c conf] [-t seconds] [-o out.hbc] [-m] [-s SOFTWARE] [-p PACKAGE]
 *          [-x] TALKGROUP
 *
 *   -m  format latitude/longitude/height as MMDVMHost does
 *   -s/-p  software / package identification strings in the configuration
 *   -x  diagnostic: stop as soon as the configuration is accepted or refused
 *   -H HOST  use this master instead of hbhost= (same credentials)
 *   -O OPTS  raw RPTO options string instead of "TS2=<talkgroup>"
 *
 * conf (default ~/.config/vocals/brandmeister.conf), outside the repo:
 *   id=<DMR ID>            password=<SelfCare hotspot password>
 *   callsign=<call>        hbhost=<master host>   [hbport=62031]
 *   [suffix=NN]            hotspot ID = id * 100 + NN (keeps a real
 *                          hotspot on the base ID connected)
 *
 * Output: records of uint64 microseconds since start, uint16 length (both
 * little-endian), then the raw datagram.
 *
 * DMRD layout: "DMRD", seq(1), src(3), dst(3), repeater id(4), flags(1:
 * bit 7 slot 2, bit 6 private call, bits 5-4 frame type 0 voice / 1 voice
 * sync / 2 data sync, bits 3-0 voice sequence or data type), stream id(4),
 * 33 bytes of the DMR burst.
 */
#include "sha256.h"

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

/* Reported simplex frequency, Hz (dashboard metadata only; nothing is
 * transmitted). Masters refuse a configuration with 0 Hz. */
#define HB_FREQ 438800000u

enum { ST_LOGIN, ST_AUTH, ST_CONFIG, ST_OPTIONS, ST_RUN };

static int g_sock;
static volatile sig_atomic_t g_stop;

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static void put32be(uint8_t *p, uint32_t v)
{
    p[0] = v >> 24; p[1] = v >> 16; p[2] = v >> 8; p[3] = v;
}

static uint32_t get24be(const uint8_t *p)
{
    return (uint32_t)p[0] << 16 | p[1] << 8 | p[2];
}

static void send_cmd(const char *tag, uint32_t id, const void *data, size_t n)
{
    uint8_t b[512];
    size_t t = strlen(tag);
    memcpy(b, tag, t);
    put32be(b + t, id);
    if (n)
        memcpy(b + t + 4, data, n);
    if (send(g_sock, b, t + 4 + n, 0) < 0)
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
    char confpath[512], line[256], outpath[512] = "";
    char pw[128] = "", call[16] = "", host[256] = "", port[8] = "62031";
    uint32_t base = 0, id, tg, salt = 0;
    int suffix = -1, state = ST_LOGIN, quiet = 0, i;
    const char *raw_opts = NULL;
    const char *host_override = NULL;
    int suffix_arg = -1;        /* -S: ID suffix, overrides suffix= */
    int mmdvm_fmt = 0, check_only = 0;
    const char *software = "vocals-hb_cap 1.0", *package = "vocals";
    double dur = 600, t0, last_tx, last_rx;
    long n_dmrd = 0, n_voice = 0, n_calls = 0;
    uint32_t cur_stream = 0;
    FILE *f, *out;
    struct addrinfo hints, *ai;
    const char *home = getenv("HOME");

    snprintf(confpath, sizeof(confpath), "%s/.config/vocals/brandmeister.conf",
             home ? home : ".");
    for (i = 1; i < argc - 1; i++) {
        if (!strcmp(argv[i], "-c"))
            snprintf(confpath, sizeof(confpath), "%s", argv[++i]);
        else if (!strcmp(argv[i], "-t"))
            dur = atof(argv[++i]);
        else if (!strcmp(argv[i], "-m"))
            mmdvm_fmt = 1;
        else if (!strcmp(argv[i], "-O"))
            raw_opts = argv[++i];
        else if (!strcmp(argv[i], "-H"))
            host_override = argv[++i];
        else if (!strcmp(argv[i], "-x"))
            check_only = 1;
        else if (!strcmp(argv[i], "-s"))
            software = argv[++i];
        else if (!strcmp(argv[i], "-p"))
            package = argv[++i];
        else if (!strcmp(argv[i], "-o"))
            snprintf(outpath, sizeof(outpath), "%s", argv[++i]);
        else if (!strcmp(argv[i], "-S"))
            suffix_arg = atoi(argv[++i]);
        else
            break;
    }
    if (i != argc - 1) {
        fprintf(stderr, "usage: hb_cap [-c conf] [-S suffix] [-t sec] [-o out.hbc] TALKGROUP\n");
        return 2;
    }
    tg = (uint32_t)strtoul(argv[i], NULL, 10);
    if (!sha256_selftest()) {
        fprintf(stderr, "sha256 self-test failed\n");
        return 1;
    }
    f = fopen(confpath, "r");
    while (f && fgets(line, sizeof(line), f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "id=", 3))
            base = (uint32_t)strtoul(line + 3, NULL, 10);
        else if (!strncmp(line, "password=", 9))
            snprintf(pw, sizeof(pw), "%s", line + 9);
        else if (!strncmp(line, "callsign=", 9))
            snprintf(call, sizeof(call), "%s", line + 9);
        else if (!strncmp(line, "hbhost=", 7))
            snprintf(host, sizeof(host), "%s", line + 7);
        else if (!strncmp(line, "hbport=", 7))
            snprintf(port, sizeof(port), "%s", line + 7);
        else if (!strncmp(line, "suffix=", 7))
            suffix = atoi(line + 7);
    }
    if (f)
        fclose(f);
    if (suffix_arg >= 0)
        suffix = suffix_arg;
    if (!base || !pw[0] || !call[0] || !host[0]) {
        fprintf(stderr, "need id=, password=, callsign=, hbhost= in %s\n", confpath);
        return 1;
    }
    id = suffix >= 0 ? base * 100 + (uint32_t)suffix : base;
    if (host_override)
        snprintf(host, sizeof(host), "%s", host_override);

    if (!outpath[0]) {
        char ts[32];
        time_t t = time(NULL);
        strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", localtime(&t));
        snprintf(outpath, sizeof(outpath), "refs/dmr/tg%u-%s.hbc", tg, ts);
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

    fprintf(stderr, "hb_cap: %s:%s as %s, ID %u, TG %u, %.0f s -> %s\n", host,
            port, call, id, tg, dur, outpath);
    t0 = last_rx = last_tx = now_s();
    send_cmd("RPTL", id, NULL, 0);

    while (!g_stop && now_s() - t0 < dur) {
        uint8_t b[512];
        ssize_t n = recv(g_sock, b, sizeof(b), 0);
        double t = now_s();

        /* Keepalive every 10 s once running. The login is sent once and
         * never repeated: re-sending to a slow master restarts its login
         * and looks like badgering. */
        if (state == ST_RUN && t - last_tx >= 10.0) {
            send_cmd("RPTPING", id, NULL, 0);
            last_tx = t;
        }
        if (t - last_rx > 30.0 && !quiet) {
            fprintf(stderr, "hb_cap: no reply for 30 s, still trying\n");
            quiet = 1;
        }
        if (n < 0) {
            if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)
                perror("recv");
            continue;
        }
        last_rx = t;
        quiet = 0;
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

        if (n >= 53 && !memcmp(b, "DMRD", 4)) {
            uint8_t fl = b[15];
            uint32_t stream = (uint32_t)b[16] << 24 | b[17] << 16 | b[18] << 8 | b[19];
            int ftype = (fl >> 4) & 3;
            n_dmrd++;
            if (ftype == 0 || ftype == 1)
                n_voice++;
            if (stream != cur_stream && ftype == 2 && (fl & 15) == 1) {
                cur_stream = stream;
                n_calls++;
                fprintf(stderr, "  [%7.1f s] call %u -> %s%u on TS%d\n", t - t0,
                        get24be(b + 5), (fl & 0x40) ? "private " : "TG ",
                        get24be(b + 8), (fl & 0x80) ? 2 : 1);
            }
        } else if (n >= 6 && !memcmp(b, "RPTACK", 6)) {
            switch (state) {
            case ST_LOGIN: {
                uint8_t m[256], d[32];
                size_t pl = strlen(pw);
                if (n < 10 || 4 + pl > sizeof(m))
                    break;
                memcpy(&salt, b + 6, 4);
                memcpy(m, b + 6, 4);
                memcpy(m + 4, pw, pl);
                sha256(m, 4 + pl, d);
                send_cmd("RPTK", id, d, 32);
                state = ST_AUTH;
                break;
            }
            case ST_AUTH: {
                char c[302];
                if (mmdvm_fmt)          /* as MMDVMHost: %08f / %09f / %03d */
                    snprintf(c, sizeof(c),
                             "%-8.8s%09u%09u%02u%02u%08f%09f%03d%-20.20s%-19.19s%c"
                             "%-124.124s%-40.40s%-40.40s",
                             call, HB_FREQ, HB_FREQ, 1u, 1u, 0.0, 0.0, 0, "Tulsa OK",
                             "RX-only test", '4', "", software, package);
                else
                    snprintf(c, sizeof(c),
                             "%-8.8s%09u%09u%02u%02u%08.4f%09.4f%03d%-20.20s%-19.19s%c"
                             "%-124.124s%-40.40s%-40.40s",
                             call, HB_FREQ, HB_FREQ, 1u, 1u, 0.0, 0.0, 0, "Tulsa OK",
                             "vocals RX-only", '4', "", software, package);
                fprintf(stderr, "hb_cap: config %zu bytes, software \"%s\", package \"%s\"%s\n",
                        strlen(c), software, package, mmdvm_fmt ? ", MMDVMHost formatting" : "");
                send_cmd("RPTC", id, c, strlen(c));
                state = ST_CONFIG;
                fprintf(stderr, "hb_cap: authenticated\n");
                break;
            }
            case ST_CONFIG: {
                char o[64];
                if (check_only) {
                    fprintf(stderr, "hb_cap: CONFIGURATION ACCEPTED (diagnostic run, disconnecting)\n");
                    g_stop = 1;
                    break;
                }
                if (raw_opts)
                    snprintf(o, sizeof(o), "%s", raw_opts);
                else
                    snprintf(o, sizeof(o), "TS2=%u", tg);
                send_cmd("RPTO", id, o, strlen(o));
                state = ST_OPTIONS;
                fprintf(stderr, "hb_cap: configured, options \"%s\"\n", o);
                break;
            }
            case ST_OPTIONS:
                state = ST_RUN;
                fprintf(stderr, "hb_cap: options accepted, listening\n");
                break;
            default:
                break;
            }
            last_tx = t;
        } else if (n >= 6 && !memcmp(b, "MSTNAK", 6)) {
            fprintf(stderr, "hb_cap: master refused (state %d)%s\n", state,
                    state == ST_AUTH ? " - check the hotspot password" :
                    state == ST_CONFIG ? " - CONFIGURATION REFUSED" : "");
            if (state == ST_OPTIONS) {
                state = ST_RUN;     /* run without the option */
            } else {
                g_stop = 1;
            }
        } else if (n >= 5 && !memcmp(b, "MSTCL", 5)) {
            fprintf(stderr, "hb_cap: master closed the connection\n");
            g_stop = 1;
        }
    }
    send_cmd("RPTCL", id, NULL, 0);
    fclose(out);
    fprintf(stderr, "hb_cap: %ld calls, %ld DMRD packets (%ld voice bursts)\n",
            n_calls, n_dmrd, n_voice);
    (void)salt;
    return 0;
}
