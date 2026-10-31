/*
 * dstar_cap.c - receive-only capture from a D-STAR reflector over the
 * DExtra protocol (XRF/XLX, UDP 30001): links one module and records every
 * packet, for studying real AMBE (D-STAR) voice frames. It never sends
 * voice (DSVT).
 *
 *   dstar_cap [-t seconds] [-o out.dsc] CALLSIGN MODULE HOST[:PORT]
 *
 *   client -> reflector  callsign(8, local module letter last) + local
 *                        module + reflector module + 0x00   link (11 bytes)
 *                        callsign(8) + 0x00                 poll, every 3 s
 *                        same as link with reflector module ' '  unlink
 *   reflector -> client  link reply ("ACK"/"NAK"), polls,
 *                        "DSVT" streams: 56-byte header packets (radio
 *                        header, MY callsign at offset 42) and 27-byte
 *                        voice packets (9 bytes AMBE + 3 bytes slow data)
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

#define LOCAL_MODULE 'B'

static int g_sock;
static volatile sig_atomic_t g_stop;

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static char g_call8[8];
static char g_module;

static void send_link(char remote)
{
    uint8_t b[11];
    memcpy(b, g_call8, 8);
    b[8] = LOCAL_MODULE;
    b[9] = (uint8_t)remote;
    b[10] = 0;
    if (send(g_sock, b, sizeof(b), 0) < 0)
        perror("send");
}

static void send_poll(void)
{
    uint8_t b[9];
    memcpy(b, g_call8, 8);
    b[8] = 0;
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
    unsigned laststream = 0xFFFFFFFF;
    long n_hdr = 0;
    const char *port = "30001";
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
        fprintf(stderr, "usage: dstar_cap [-t sec] [-o out.dsc] CALLSIGN MODULE HOST[:PORT]\n");
        return 2;
    }
    snprintf(call, sizeof(call), "%-7.7s", argv[i]);
    memcpy(g_call8, call, 7);
    g_call8[7] = LOCAL_MODULE;
    g_module = argv[i + 1][0];
    snprintf(host, sizeof(host), "%s", argv[i + 2]);
    if ((colon = strchr(host, ':')) != NULL) {
        *colon = 0;
        port = colon + 1;
    }
    if (!outpath[0]) {
        char ts[32];
        time_t t = time(NULL);
        strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", localtime(&t));
        snprintf(outpath, sizeof(outpath), "refs/dstar/%s%c-%s.dsc", host, g_module, ts);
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

    fprintf(stderr, "dstar_cap: %s:%s module %c as %.8s, %.0f s -> %s\n", host, port,
            g_module, g_call8, dur, outpath);
    t0 = last_rx = last_tx = now_s();
    send_link(g_module);

    while (!g_stop && now_s() - t0 < dur) {
        uint8_t b[512];
        ssize_t n = recv(g_sock, b, sizeof(b), 0);
        double t = now_s();

        if (t - last_tx >= 3.0) {
            send_poll();
            last_tx = t;
        }
        if (t - last_rx > 30.0) {
            fprintf(stderr, "dstar_cap: no reply for 30 s, giving up\n");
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
        if (n == 14) {
            fprintf(stderr, "dstar_cap: link reply %.3s\n", (const char *)b + 10);
        } else if (n == 9) {
            n_poll++;
        } else if (n >= 27 && !memcmp(b, "DSVT", 4)) {
            unsigned stream = (unsigned)b[12] | (unsigned)b[13] << 8;
            n_data++;
            if (n == 56) {
                n_hdr++;
                if (stream != laststream) {
                    laststream = stream;
                    n_calls++;
                    fprintf(stderr, "  [%7.1f s] MY %.8s/%.4s  UR %.8s  RPT1 %.8s\n", t - t0,
                            (const char *)b + 42, (const char *)b + 50,
                            (const char *)b + 34, (const char *)b + 26);
                }
            }
        } else if (n_data == 0 && n != 9) {
            fprintf(stderr, "dstar_cap: %d-byte packet\n", (int)n);
        }
    }
    send_link(' ');
    fclose(out);
    fprintf(stderr, "dstar_cap: %ld transmissions, %ld DSVT packets (%ld headers), %ld polls\n",
            n_calls, n_data, n_hdr, n_poll);
    return 0;
}
