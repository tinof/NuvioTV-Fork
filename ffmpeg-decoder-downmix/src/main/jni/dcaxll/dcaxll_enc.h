/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Copyright (C) 2026 tinof
 *
 * dcaxll_enc: DCA core + ExSS + XLL access-unit writer (ETSI TS 102 114)
 * for mono, stereo and 5.1 48 kHz / 24-bit PCM. Its output is compatible
 * with DTS-HD Master Audio decoders.
 *
 * Portable C17, no external dependencies, no globals, no allocation after
 * dcaxll_enc_create(). One call to dcaxll_enc_encode_unit() turns 512 PCM
 * samples per channel plus one DTS core frame (produced elsewhere, e.g. by
 * FFmpeg's "dca" encoder) into one access unit:
 *
 *   [core frame, zero-padded to 4 bytes][ExSS header][XLL frame]
 *
 * The XLL is coded independently of the core (all nResidualChEncode bits
 * set), so the lossless decode does not depend on the core's content. The
 * caller is responsible for time-aligning the core with the PCM (see
 * README.md: with FFmpeg's dcaenc, pair core packet N+1 with PCM unit N).
 *
 * Field-level contract: docs/WRITER_SPEC.md.
 */
#ifndef DCAXLL_ENC_H
#define DCAXLL_ENC_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define DCAXLL_UNIT_SAMPLES 512 /* samples per channel per access unit */
#define DCAXLL_MAX_CHANNELS 6
#define DCAXLL_MAX_ADAPT_ORDER 15 /* highest adaptive predictor order */
#define DCAXLL_MAX_SEGMENTS 8     /* segments per unit with seg_search */

/* Error codes (negative return values of dcaxll_enc_encode_unit). */
#define DCAXLL_ERR_ARG       (-1) /* NULL pointer or bad argument */
#define DCAXLL_ERR_CORE      (-2) /* core frame missing, bad sync or truncated */
#define DCAXLL_ERR_CORE_FMT  (-3) /* core frame is not 48 kHz / 512 samples, or its
                                      channel mode (AMODE) or LFE flag (LFF) does
                                      not match the configured channels */
#define DCAXLL_ERR_SPACE     (-4) /* out_cap too small */
#define DCAXLL_ERR_INTERNAL  (-5) /* size limit exceeded (should not happen) */

/* ExSS shape. Both decode bit-exactly in FFmpeg and foo86 dcadec. */
enum dcaxll_exss_profile {
    /* 36-byte ExSS header, 16-byte asset descriptor, extension mask 0x201
     * (core in core substream + XLL), XLL sync declared present at offset 0.
     * This is the shape of official Core+XLL streams (Swift reference notes). */
    DCAXLL_EXSS_OFFICIAL = 0,
    /* 28-byte ExSS header, 11-byte descriptor, mask 0x200, no XLL sync fields. */
    DCAXLL_EXSS_MINIMAL = 1,
};

typedef struct dcaxll_config {
    int channels;          /* 1 (centre), 2 (L, R) or 6 (5.1: L, R, C, LFE, Ls, Rs,
                              the WAV and FFmpeg 5.1(side) order) */
    int sample_rate;       /* must be 48000 */
    int pcm_bits;          /* must be 24 */
    int exss_profile;      /* enum dcaxll_exss_profile, default OFFICIAL */
    /* The defaults are the grammar of official delivery streams (Swift
     * reference): fixed orders 0/1, Rice for every active segment, no hybrid
     * Rice. Orders 2/3, linear and hybrid codes are an experiment: every
     * software decoder accepts them, but no hardware evidence exists. */
    int max_fixed_order;   /* highest fixed predictor order tried, 0..3, default 1.
                              An order whose residuals need more than 24 bits
                              in a frame is skipped. */
    int max_adapt_order;   /* highest adaptive (LPC) predictor order tried, 0..15,
                              default 0 = none. Each channel takes the cheapest
                              of the fixed orders and the adaptive orders. The
                              warm-up samples of an adaptive predictor get a
                              Rice parameter of their own (part A). */
    int seg_search;        /* 1: per unit, the cheapest of 2 x 256, 4 x 128 and
                              8 x 64 samples per segment; 0 (default): always
                              2 x 256 */
    int allow_linear;      /* 1: linear code allowed for non-zero segments;
                              0 (default): non-zero segments always use Rice.
                              All-zero segments always use linear width 0. */
    int allow_hybrid;      /* 1: hybrid Rice allowed; 0 (default): never */
    int max_unary;         /* longest Rice unary run written, 0..32, default 22
                              (hardware readers are bounded); 0 = unbounded.
                              Values above 22 and 0 are for tests only. */
    int min_size_bits;     /* floor for nBits4FrameFsize and nBits4SSize, default 7 */
    int patch_core_header; /* 1 (default): in the copied core, set CHIST = 1 and
                              PCMR = 6 (24-bit source) as official encoders do,
                              if the core has no header CRC (CPF = 0) */
} dcaxll_config;

/* Per-unit statistics, filled by dcaxll_enc_encode_unit when info != NULL.
 * Channel indices are the caller's (the order of pcm[]), not the coded order. */
typedef struct dcaxll_unit_info {
    size_t core_bytes;     /* core bytes written including 4-byte padding */
    size_t exss_bytes;     /* ExSS header bytes */
    size_t xll_bytes;      /* XLL frame bytes (nLLFrameSize) */
    int fixed_order[DCAXLL_MAX_CHANNELS];
    int adapt_order[DCAXLL_MAX_CHANNELS]; /* 0 = fixed predictor */
    int nseg;              /* segments in this unit: 2, 4 or 8 */
    /* per segment and channel: 0 = zero (linear width 0), 1 = linear,
       2 = Rice, 3 = hybrid Rice */
    int code[DCAXLL_MAX_SEGMENTS][DCAXLL_MAX_CHANNELS];
    int param[DCAXLL_MAX_SEGMENTS][DCAXLL_MAX_CHANNELS]; /* Rice k or linear width */
    int clipped;           /* input samples clamped to the 24-bit range */
} dcaxll_unit_info;

/* Upper bound of the ExSS + XLL bytes of one access unit. Each segment of
 * each channel is coded with at most 32 bits per sample plus its parameters;
 * the bound adds every header at its largest size. */
#define DCAXLL_MAX_EXT_BYTES(nch) \
    (64 + 160 + 2 * (8 + (size_t)(nch) * (8 + 256 * 4 + 256 * 2)))

/* Upper bound of one whole access unit for a given core frame size. */
#define DCAXLL_MAX_UNIT_BYTES(nch, core_size) \
    ((((size_t)(core_size) + 3) & ~(size_t)3) + DCAXLL_MAX_EXT_BYTES(nch))

/* Tight upper bound of the ExSS + XLL bytes, valid for every configuration.
 * The input is clamped to 24 bits and every chosen predictor order has
 * residuals of at most 24 bits, so each zigzagged value is below 2^24 and
 * Rice k = 24 (all quotients 0, 25 bits per sample) is always a candidate
 * within any unary bound, for part A as well. The writer takes the cheapest
 * code, so a channel costs at most 2 + 2 * 5 + n * 25 bits in a segment of n
 * samples. The largest total is the layout of 8 segments of 64 samples:
 * 1612 bits per channel, so a segment is at most 1 + nch * 202 bytes. The
 * rest is the headers: ExSS 64, XLL common header 32, NAVI 32, DWORD padding
 * 3, and the channel-set header, at most 45 + 125 * nch bits plus its CRC:
 * 64 bytes cover 1 and 2 channels, 8 + 16 * nch bytes cover 6 (102 bytes at
 * order 15). A stereo unit with a 2012-byte core is at most 5447 bytes,
 * inside the 8172-byte payload of a 2-channel IEC 61937 DTS-HD burst (period
 * 2048); a 5.1 unit with the same core is at most 11951 bytes, inside the
 * 32748-byte payload of the 8-channel burst (period 8192). */
#define DCAXLL_MAX_EXT_BYTES_24(nch) \
    ((size_t)(64 + 32 + ((nch) > 2 ? 8 + 16 * (nch) : 64) + 32 + 3) + \
     8 * (1 + (size_t)(nch) * 202))

/* Tight upper bound of one whole access unit (see DCAXLL_MAX_EXT_BYTES_24). */
#define DCAXLL_MAX_UNIT_BYTES_24(nch, core_size) \
    ((((size_t)(core_size) + 3) & ~(size_t)3) + DCAXLL_MAX_EXT_BYTES_24(nch))

typedef struct dcaxll_enc dcaxll_enc;

/* Fills *cfg with the defaults for the given channel count. */
void dcaxll_config_default(dcaxll_config *cfg, int channels);

/* Returns NULL on a bad configuration or allocation failure. */
dcaxll_enc *dcaxll_enc_create(const dcaxll_config *cfg);
void dcaxll_enc_destroy(dcaxll_enc *enc);

/*
 * Encodes one access unit.
 *   pcm[c][i]  : 512 samples for channel c (c < channels), 24-bit values
 *                (-8388608..8388607) in int32_t. Values outside are clamped
 *                and counted in info->clipped. Six channels come in the
 *                order L, R, C, LFE, Ls, Rs; the writer codes them as C, L,
 *                R, Ls, Rs, LFE1.
 *   core       : one complete DTS core frame (sync 7FFE8001), 48 kHz, 512
 *                samples (NBLKS 15), matching the configuration: mono
 *                (AMODE 0) or stereo (AMODE 2) without LFE, or for 6
 *                channels C, L, R, Ls, Rs (AMODE 9) with LFE (LFF 2), as
 *                FFmpeg's dcaenc writes 5.1(side). Its FSIZE field decides
 *                how many bytes are copied. The caller's buffer is never
 *                modified (see patch_core_header).
 *   out/out_cap: destination; DCAXLL_MAX_UNIT_BYTES() is always enough.
 * Returns the number of bytes written or a negative DCAXLL_ERR_* code.
 */
long dcaxll_enc_encode_unit(dcaxll_enc *enc, const int32_t *const pcm[],
                             const uint8_t *core, size_t core_size,
                             uint8_t *out, size_t out_cap,
                             dcaxll_unit_info *info);

/* Reads the FSIZE (bytes) of a DTS core frame, or returns a negative error. */
long dcaxll_core_frame_size(const uint8_t *core, size_t core_size);

/* CRC-16/CCITT-FALSE as used by DTS headers (exposed for tests). */
uint16_t dcaxll_crc16(const uint8_t *data, size_t len);

#ifdef __cplusplus
}
#endif

#endif /* DCAXLL_ENC_H */
