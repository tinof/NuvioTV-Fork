/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Copyright (C) 2026 tinof
 *
 * dcaxll_enc: DCA core + ExSS + XLL access-unit writer (ETSI TS 102 114).
 * See dcaxll_enc.h for the API and docs/WRITER_SPEC.md for every field.
 * Section numbers (§) below refer to docs/WRITER_SPEC.md.
 */
#include "dcaxll_enc.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define FRAME_LOG2   9                 /* 512 samples per frame */
#define MAX_SEG_LOG2 8                 /* 2 segments x 256 samples (the default) */
#define MIN_SEG_LOG2 6                 /* 8 segments x 64 samples */
#define MAX_NSEG     (1 << (FRAME_LOG2 - MIN_SEG_LOG2))
#define MAX_SEG      (1 << MAX_SEG_LOG2)
#define NABITS       5                 /* storage width 24, 1 set, 1 band */
#define MAX_ORDER    3
#define MAX_ADAPT    DCAXLL_MAX_ADAPT_ORDER
#define MAX_ISO      255               /* nIsoSamples has the segment's log2 bits */

_Static_assert(MAX_NSEG == DCAXLL_MAX_SEGMENTS, "dcaxll_unit_info holds every segment");
#define CHMASK_BITS  8                 /* nBits4ChMask */

#define SYNC_EXSS 0x64582025u
#define SYNC_XLL  0x41A29547u
#define SYNC_CORE 0x7FFE8001u

enum { CODE_ZERO = 0, CODE_LINEAR = 1, CODE_RICE = 2, CODE_HYBRID = 3 };

/* Everything that depends on the channel count (§2, §3.2, §4.2, §5). The
 * caller passes the channels in WAV / FFmpeg order; the XLL codes them in
 * ascending speaker-mask bit order, so coded slot k takes caller channel
 * src[k]. */
typedef struct chlayout {
    int channels;
    uint32_t amode;              /* core AMODE */
    uint32_t lff;                /* core LFF (0 = no LFE) */
    uint32_t ch_mask;            /* XLL nChMask: one bit per speaker */
    uint32_t spkr_mask;          /* ExSS nuSpkrActivityMask: one bit per pair */
    int src[DCAXLL_MAX_CHANNELS];
} chlayout;

static const chlayout layouts[] = {
    { 1, 0, 0, 0x01, 0x01, { 0 } },                 /* C */
    { 2, 2, 0, 0x06, 0x02, { 0, 1 } },              /* L, R */
    /* C, L, R, Ls, Rs, LFE1 from L, R, C, LFE, Ls, Rs; pairs C, LR, LsRs, LFE1 */
    { 6, 9, 2, 0x3F, 0x0F, { 2, 0, 1, 4, 5, 3 } },
};

static const chlayout *find_layout(int channels)
{
    for (size_t i = 0; i < sizeof(layouts) / sizeof(layouts[0]); i++)
        if (layouts[i].channels == channels)
            return &layouts[i];
    return NULL;
}

typedef struct segcode {
    int type;
    int param;            /* part B: Rice k, or linear width (0 for CODE_ZERO) */
    int npa;              /* part A samples: the adaptive order in segment 0, else 0 */
    int pa;               /* part A: Rice k, or linear width */
    int hw;               /* hybrid linear width */
    int niso;
    uint32_t bits;        /* parameter + sample bits of this channel */
    uint8_t iso[MAX_ISO]; /* isolated positions (hybrid only) */
} segcode;

/* worst case per segment: 2 flag bits + per channel (params + iso list +
 * 256 samples * 32 bits), rounded up generously */
#define SEGBUF_BYTES (8 + DCAXLL_MAX_CHANNELS * (8 + MAX_ISO + 1 + MAX_SEG * 4))

struct dcaxll_enc {
    dcaxll_config cfg;
    const chlayout *lay;
    int32_t x[DCAXLL_MAX_CHANNELS][DCAXLL_UNIT_SAMPLES];
    int32_t res[MAX_ORDER + 1][DCAXLL_UNIT_SAMPLES];
    int32_t lres[DCAXLL_UNIT_SAMPLES];              /* one adaptive candidate */
    uint32_t u[MAX_SEG];
    segcode cand[MAX_NSEG];                         /* scratch for one candidate */
    segcode code[DCAXLL_MAX_CHANNELS][MAX_NSEG];   /* chosen codes */
    segcode trial[DCAXLL_MAX_CHANNELS][MAX_NSEG];  /* segment search scratch */
    int32_t best_res[DCAXLL_MAX_CHANNELS][DCAXLL_UNIT_SAMPLES];
    int order[DCAXLL_MAX_CHANNELS];                 /* fixed order (adapt = 0) */
    int adapt[DCAXLL_MAX_CHANNELS];                 /* adaptive order, 0 = none */
    int refl[DCAXLL_MAX_CHANNELS][MAX_ADAPT];       /* signed table indices */
    int seg_log2;                                   /* samples per segment, log2 */
    uint8_t seg[MAX_NSEG][SEGBUF_BYTES];
    size_t seg_bytes[MAX_NSEG];
};

/* ------------------------------------------------------------------ */
/* Bit writer (MSB first)                                              */

typedef struct bw {
    uint8_t *buf;
    size_t cap, pos;   /* bytes */
    uint64_t acc;
    unsigned nacc;     /* pending bits in acc (< 8 between calls) */
    int err;
} bw;

static void bw_init(bw *b, uint8_t *buf, size_t cap)
{
    b->buf = buf; b->cap = cap; b->pos = 0; b->acc = 0; b->nacc = 0; b->err = 0;
}

static void bw_put(bw *b, unsigned n, uint32_t v)
{
    if (!n)
        return;
    if (n < 32)
        v &= (1u << n) - 1;
    b->acc = (b->acc << n) | v;
    b->nacc += n;
    while (b->nacc >= 8) {
        b->nacc -= 8;
        if (b->pos < b->cap)
            b->buf[b->pos++] = (uint8_t)(b->acc >> b->nacc);
        else
            b->err = 1;
    }
}

static void bw_zeros(bw *b, uint32_t n)
{
    while (n >= 32) { bw_put(b, 32, 0); n -= 32; }
    bw_put(b, n, 0);
}

static void bw_align(bw *b)
{
    if (b->nacc)
        bw_put(b, 8 - b->nacc, 0);
}

static size_t bw_bits(const bw *b) { return b->pos * 8 + b->nacc; }

/* Overwrites n bits at bit position pos of an already flushed buffer. */
static void patch_bits(uint8_t *buf, size_t pos, unsigned n, uint32_t v)
{
    for (unsigned i = 0; i < n; i++) {
        size_t bit = pos + i;
        unsigned shift = 7 - (unsigned)(bit & 7);
        uint8_t m = (uint8_t)(1u << shift);
        if ((v >> (n - 1 - i)) & 1)
            buf[bit >> 3] |= m;
        else
            buf[bit >> 3] &= (uint8_t)~m;
    }
}

static uint32_t read_bits(const uint8_t *buf, size_t pos, unsigned n)
{
    uint32_t v = 0;
    for (unsigned i = 0; i < n; i++) {
        size_t bit = pos + i;
        v = (v << 1) | ((buf[bit >> 3] >> (7 - (bit & 7))) & 1u);
    }
    return v;
}

/* ------------------------------------------------------------------ */
/* CRC-16/CCITT-FALSE (§0)                                             */

uint16_t dcaxll_crc16(const uint8_t *data, size_t len)
{
    uint16_t crc = 0xFFFF;
    for (size_t i = 0; i < len; i++) {
        crc ^= (uint16_t)(data[i] << 8);
        for (int j = 0; j < 8; j++)
            crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
    }
    return crc;
}

static void put_crc(uint8_t *p, uint16_t crc)
{
    p[0] = (uint8_t)(crc >> 8);
    p[1] = (uint8_t)crc;
}

/* ------------------------------------------------------------------ */

static unsigned bitlen(uint32_t v)
{
    unsigned n = 0;
    while (v) { n++; v >>= 1; }
    return n;
}

static uint32_t zigzag(int32_t v)
{
    return ((uint32_t)v << 1) ^ (v < 0 ? 0xFFFFFFFFu : 0u);
}

void dcaxll_config_default(dcaxll_config *cfg, int channels)
{
    memset(cfg, 0, sizeof(*cfg));
    cfg->channels = channels;
    cfg->sample_rate = 48000;
    cfg->pcm_bits = 24;
    cfg->exss_profile = DCAXLL_EXSS_OFFICIAL;
    /* Swift-like delivery grammar (Swift notes section 7, rows 5-6): fixed
     * orders 0/1, Rice for every active segment, no hybrid Rice. */
    cfg->max_fixed_order = 1;
    cfg->max_adapt_order = 0;
    cfg->seg_search = 0;
    cfg->allow_linear = 0;
    cfg->allow_hybrid = 0;
    cfg->max_unary = 22;
    cfg->min_size_bits = 7;
    cfg->patch_core_header = 1;
}

dcaxll_enc *dcaxll_enc_create(const dcaxll_config *cfg)
{
    if (!cfg || !find_layout(cfg->channels) ||
        cfg->sample_rate != 48000 || cfg->pcm_bits != 24 ||
        (cfg->exss_profile != DCAXLL_EXSS_OFFICIAL &&
         cfg->exss_profile != DCAXLL_EXSS_MINIMAL) ||
        cfg->max_fixed_order < 0 || cfg->max_fixed_order > MAX_ORDER ||
        cfg->max_adapt_order < 0 || cfg->max_adapt_order > MAX_ADAPT ||
        cfg->max_unary < 0 || cfg->max_unary > 32 || cfg->min_size_bits < 1 || cfg->min_size_bits > 16)
        return NULL;
    dcaxll_enc *e = calloc(1, sizeof(*e));
    if (e) {
        e->cfg = *cfg;
        e->lay = find_layout(cfg->channels);
    }
    return e;
}

void dcaxll_enc_destroy(dcaxll_enc *enc)
{
    free(enc);
}

/* ------------------------------------------------------------------ */
/* Entropy code choice for one channel in one segment (§4.6)          */

static uint64_t rice_bits(const uint32_t *u, int n, unsigned k)
{
    uint64_t sum = 0;
    for (int i = 0; i < n; i++)
        sum += u[i] >> k;
    return sum + (uint64_t)n * (1 + k);
}

/* Cheapest Rice parameter for n values whose quotients all stay within the
 * unary bound cap (0 = unbounded); the smallest one on a tie. The cost is
 * convex in k (the quotient sum halves with rounding, the remainder bits
 * grow linearly), so a walk from an estimate finds the same k as a full
 * search. */
static unsigned rice_best(const uint32_t *u, int n, uint32_t maxu, uint64_t sum,
                          uint32_t cap, uint64_t *bits)
{
    const unsigned kmax = bitlen(maxu);    /* every quotient 0; more only adds bits */
    unsigned kmin = 0;
    while (cap && (maxu >> kmin) > cap)
        kmin++;
    unsigned k = bitlen((uint32_t)(sum / (uint64_t)n));
    if (k < kmin)
        k = kmin;
    if (k > kmax)
        k = kmax;
    uint64_t c = rice_bits(u, n, k);
    int moved = 0;
    while (k > kmin) {
        uint64_t d = rice_bits(u, n, k - 1);
        if (d > c)
            break;
        c = d; k--; moved = 1;
    }
    while (!moved && k < kmax) {
        uint64_t d = rice_bits(u, n, k + 1);
        if (d >= c)
            break;
        c = d; k++;
    }
    *bits = c;
    return k;
}

static unsigned linear_width(uint32_t maxu)
{
    unsigned w = bitlen(maxu);
    return w == 1 ? 2 : w;                 /* width 1 cannot be signalled */
}

/* u holds the n samples of the segment. The first npa of them are part A
 * (the warm-up samples of an adaptive predictor, segment 0 only) and have a
 * code parameter of their own; first = segment 0, which always carries the
 * part A parameter field. */
static void choose_code(const dcaxll_config *cfg, const uint32_t *u, int n, int seg_log2,
                        int npa, int first, segcode *sc)
{
    const uint32_t alloc_bits = first ? 2 * NABITS : NABITS; /* part A + part B */
    const uint32_t cap = (uint32_t)cfg->max_unary;
    const uint32_t *ub = u + npa;
    const int nb = n - npa;
    uint32_t maxa = 0, maxb = 0;
    uint64_t suma = 0, sumb = 0;
    for (int i = 0; i < npa; i++) {
        if (u[i] > maxa)
            maxa = u[i];
        suma += u[i];
    }
    for (int i = 0; i < nb; i++) {
        if (ub[i] > maxb)
            maxb = ub[i];
        sumb += ub[i];
    }

    sc->niso = 0;
    sc->hw = 0;
    sc->npa = npa;
    sc->pa = 0;
    if (maxa == 0 && maxb == 0) {          /* linear, width 0: all zero */
        sc->type = CODE_ZERO;
        sc->param = 0;
        sc->bits = 1 + alloc_bits;
        return;
    }

    const unsigned mbl = bitlen(maxb);
    uint64_t best = UINT64_MAX;
    int best_type = CODE_RICE, best_k = 31, best_pa = 0;
    uint32_t best_t = 0;

    if (cfg->allow_linear) {
        unsigned wa = linear_width(maxa), wb = linear_width(maxb);
        best = 1 + alloc_bits + (uint64_t)npa * wa + (uint64_t)nb * wb;
        best_type = CODE_LINEAR;
        best_k = (int)wb;
        best_pa = (int)wa;
    }

    /* part A of a Rice or hybrid segment: Rice with its own parameter */
    uint64_t bits_a = 0;
    unsigned ka = 0;
    if (npa)
        ka = rice_best(u, npa, maxa, suma, cap, &bits_a);

    if (!cfg->allow_hybrid) {
        uint64_t bits_b;
        unsigned k = rice_best(ub, nb, maxb, sumb, cap, &bits_b);
        uint64_t c = 2 + alloc_bits + bits_a + bits_b;
        if (c < best) {
            best = c; best_type = CODE_RICE; best_k = (int)k; best_pa = (int)ka;
        }
    } else {
        const uint32_t max_iso = (1u << seg_log2) - 1;
        /* k beyond mbl only adds bits; k = mbl gives every quotient 0. */
        for (unsigned k = 0; k <= mbl && k <= 31; k++) {
            const uint32_t maxq = maxb >> k;
            /* hybrid: isolate every sample whose quotient exceeds t, coded with
             * width hw = mbl (the largest sample is always isolated first). */
            uint32_t t = (uint32_t)mbl + 8 > k + 1 ? (uint32_t)mbl + 8 - (k + 1) : 0;
            if (cap && cap < t)            /* q + 1 + k > hw + 8 -> isolate */
                t = cap;
            uint64_t sum_all = 0, sum_keep = 0;
            uint32_t niso = 0;
            for (int i = 0; i < nb; i++) {
                uint32_t q = ub[i] >> k;
                sum_all += q;
                if (q > t)
                    niso++;
                else
                    sum_keep += q;
            }
            if (!cap || maxq <= cap) {
                uint64_t c = 2 + alloc_bits + bits_a + sum_all + (uint64_t)nb * (1 + k);
                if (c < best) {
                    best = c; best_type = CODE_RICE; best_k = (int)k; best_pa = (int)ka;
                }
            }
            if (niso > 0 && niso <= max_iso && mbl >= 1) {
                uint64_t c = 2 + NABITS + alloc_bits + bits_a + (uint64_t)seg_log2 +
                             (uint64_t)niso * ((uint64_t)seg_log2 + mbl) +
                             sum_keep + (uint64_t)(nb - (int)niso) * (1 + k);
                if (c < best) {
                    best = c; best_type = CODE_HYBRID; best_k = (int)k; best_pa = (int)ka;
                    best_t = t;
                }
            }
        }
    }

    sc->type = best_type;
    sc->param = best_k;
    sc->pa = best_pa;
    sc->bits = (uint32_t)best;
    if (best_type == CODE_HYBRID) {
        sc->hw = (int)mbl;
        for (int i = 0; i < nb; i++)
            if ((ub[i] >> best_k) > best_t)
                sc->iso[sc->niso++] = (uint8_t)i;
    }
}

static int put_rice(bw *b, uint32_t v, unsigned k, uint32_t cap)
{
    if (cap && (v >> k) > cap)
        return -1;
    bw_zeros(b, v >> k);
    bw_put(b, 1, 1);
    bw_put(b, k, v);
    return 0;
}

/* Writes the n samples of one channel: part A, then part B. Returns 0, or -1
 * if a Rice quotient would exceed the configured unary bound (cannot happen
 * by construction). */
static int write_samples(bw *b, const uint32_t *u, int n, int seg_log2, const segcode *sc,
                         uint32_t cap)
{
    const uint32_t *ub = u + sc->npa;
    const int nb = n - sc->npa;
    switch (sc->type) {
    case CODE_ZERO:
        break;
    case CODE_LINEAR:
        for (int i = 0; i < sc->npa; i++)
            bw_put(b, (unsigned)sc->pa, u[i]);
        for (int i = 0; i < nb; i++)
            bw_put(b, (unsigned)sc->param, ub[i]);
        break;
    case CODE_RICE:
    case CODE_HYBRID: {
        const unsigned k = (unsigned)sc->param;
        int next_iso = 0;
        for (int i = 0; i < sc->npa; i++)
            if (put_rice(b, u[i], (unsigned)sc->pa, cap) < 0)
                return -1;
        if (sc->type == CODE_HYBRID) {
            bw_put(b, (unsigned)seg_log2, (uint32_t)sc->niso);
            for (int j = 0; j < sc->niso; j++)
                bw_put(b, (unsigned)seg_log2, sc->iso[j]);
        }
        for (int i = 0; i < nb; i++) {
            if (next_iso < sc->niso && sc->iso[next_iso] == i) {
                bw_put(b, (unsigned)sc->hw, ub[i]);
                next_iso++;
                continue;
            }
            if (put_rice(b, ub[i], k, cap) < 0)
                return -1;
        }
        break;
    }
    }
    return 0;
}

/* Codes of one channel for a whole frame of residuals in the given segment
 * layout. Returns the parameter and sample bits. */
static uint64_t code_frame(dcaxll_enc *e, const int32_t *res, int npa, int seg_log2, segcode *out)
{
    const int n = 1 << seg_log2, nseg = DCAXLL_UNIT_SAMPLES >> seg_log2;
    uint64_t total = 0;
    for (int s = 0; s < nseg; s++) {
        for (int i = 0; i < n; i++)
            e->u[i] = zigzag(res[s * n + i]);
        choose_code(&e->cfg, e->u, n, seg_log2, s == 0 ? npa : 0, s == 0, &out[s]);
        total += out[s].bits;
    }
    return total;
}

/* ------------------------------------------------------------------ */
/* Adaptive prediction (§4.5a)                                        */

/* Quantised reflection coefficients, Q16 (ETSI TS 102 114 table; the decoder
 * reads a signed 8-bit index into it). */
static const uint16_t refl_table[128] = {
        0,  3070,  5110,  7140,  9156, 11154, 13132, 15085,
    17010, 18904, 20764, 22588, 24373, 26117, 27818, 29474,
    31085, 32648, 34164, 35631, 37049, 38418, 39738, 41008,
    42230, 43404, 44530, 45609, 46642, 47630, 48575, 49477,
    50337, 51157, 51937, 52681, 53387, 54059, 54697, 55302,
    55876, 56421, 56937, 57426, 57888, 58326, 58741, 59132,
    59502, 59852, 60182, 60494, 60789, 61066, 61328, 61576,
    61809, 62029, 62236, 62431, 62615, 62788, 62951, 63105,
    63250, 63386, 63514, 63635, 63749, 63855, 63956, 64051,
    64140, 64224, 64302, 64376, 64446, 64512, 64573, 64631,
    64686, 64737, 64785, 64830, 64873, 64913, 64950, 64986,
    65019, 65050, 65079, 65107, 65133, 65157, 65180, 65202,
    65222, 65241, 65259, 65275, 65291, 65306, 65320, 65333,
    65345, 65357, 65368, 65378, 65387, 65396, 65405, 65413,
    65420, 65427, 65434, 65440, 65446, 65451, 65456, 65461,
    65466, 65470, 65474, 65478, 65481, 65485, 65488, 65491
};

static int refl_quantise(double k)
{
    const double target = fabs(k) * 65536.0;
    int lo = 0, hi = 127;
    while (lo < hi) {                      /* first entry >= target */
        int mid = (lo + hi) / 2;
        if (refl_table[mid] < target)
            lo = mid + 1;
        else
            hi = mid;
    }
    if (lo > 0 && target - refl_table[lo - 1] <= refl_table[lo] - target)
        lo--;
    return k < 0 ? -lo : lo;
}

/* Burg's lattice method over the frame: stage m picks the reflection
 * coefficient that minimises the forward plus backward error energy of the
 * samples that have m predecessors inside the frame. Nothing is windowed or
 * zero-extended, which matters here: the decoder predicts from the true
 * samples of the frame, and band-limited content (decoded AAC) has a
 * prediction gain that the edge terms of the autocorrelation method swamp.
 * Each coefficient is quantised to the table before the errors are updated,
 * so later stages make up for the rounding of earlier ones. idx[0..p) is
 * the predictor of order p for every p up to the return value. */
static int lpc_analyse(const int32_t *x, int maxorder, int *idx)
{
    double f[DCAXLL_UNIT_SAMPLES], b[DCAXLL_UNIT_SAMPLES];
    for (int i = 0; i < DCAXLL_UNIT_SAMPLES; i++)
        f[i] = b[i] = (double)x[i];
    int p = 0;
    while (p < maxorder) {
        const int m = p + 1;
        double num = 0, den = 0;
        for (int n = m; n < DCAXLL_UNIT_SAMPLES; n++) {
            num += f[n] * b[n - 1];
            den += f[n] * f[n] + b[n - 1] * b[n - 1];
        }
        if (!(den > 0))
            break;                         /* nothing left to predict */
        const int q = refl_quantise(-2.0 * num / den);   /* |k| <= 1 by construction */
        const double kq = (q < 0 ? -1.0 : 1.0) * refl_table[q < 0 ? -q : q] / 65536.0;
        for (int n = DCAXLL_UNIT_SAMPLES - 1; n >= m; n--) {
            const double fn = f[n], bn = b[n - 1];
            f[n] = fn + kq * bn;
            b[n] = bn + kq * fn;
        }
        idx[p++] = q;
    }
    return p;
}

static int32_t mul16(int32_t a, int32_t b)
{
    return (int32_t)(uint32_t)(((int64_t)a * b + 32768) >> 16);
}

/* Reflection indices -> direct-form coefficients, the decoder's own
 * recursion (FFmpeg dca_xll.c chs_filter_band_data). */
static void lpc_coeffs(const int *idx, int order, int32_t *coeff)
{
    for (int j = 0; j < order; j++) {
        const int32_t rc = idx[j] < 0 ? -(int32_t)refl_table[-idx[j]] : (int32_t)refl_table[idx[j]];
        for (int k = 0; k < (j + 1) / 2; k++) {
            int32_t tmp1 = coeff[k], tmp2 = coeff[j - k - 1];
            coeff[k] = tmp1 + mul16(rc, tmp2);
            coeff[j - k - 1] = tmp2 + mul16(rc, tmp1);
        }
        coeff[j] = rc;
    }
}

/* Residuals of the decoder's adaptive predictor: res[n] = x[n] + pred(n),
 * the first `order` samples unpredicted. Returns 0 if a residual needs more
 * than the declared 24 bits. */
static int lpc_residual(const int32_t *x, const int32_t *coeff, int order, int32_t *res)
{
    for (int n = 0; n < order; n++)
        res[n] = x[n];
    for (int n = order; n < DCAXLL_UNIT_SAMPLES; n++) {
        int64_t err = 0;
        for (int i = 1; i <= order; i++)
            err += (int64_t)x[n - i] * coeff[i - 1];
        int32_t pred = (int32_t)(uint32_t)((err + 32768) >> 16);   /* norm16 */
        if (pred > 8388607)                                        /* clip23 */
            pred = 8388607;
        else if (pred < -8388608)
            pred = -8388608;
        const int32_t v = x[n] + pred;
        if (v > 8388607 || v < -8388608)
            return 0;
        res[n] = v;
    }
    return 1;
}

/* Chooses the predictor and the entropy codes of channel c, for the default
 * layout of 2 segments. */
static void analyse_channel(dcaxll_enc *e, int c)
{
    const int maxo = e->cfg.max_fixed_order;
    const int nseg = DCAXLL_UNIT_SAMPLES >> MAX_SEG_LOG2;
    uint64_t best = UINT64_MAX;

    e->adapt[c] = 0;
    memcpy(e->res[0], e->x[c], sizeof(e->res[0]));
    for (int o = 1; o <= maxo; o++) {
        e->res[o][0] = e->res[o - 1][0];
        for (int k = 1; k < DCAXLL_UNIT_SAMPLES; k++)
            e->res[o][k] = e->res[o - 1][k] - e->res[o - 1][k - 1];
    }
    for (int o = 0; o <= maxo; o++) {
        /* The stream declares 24-bit resolution and storage width. Prediction
         * restarts every frame, so the warm-up residuals of orders >= 1 can
         * need 25 bits or more (a full-scale step): skip such an order. Order
         * 0 always fits, because the input is clamped to 24 bits. */
        if (o > 0) {
            int wide = 0;
            for (int k = 0; k < DCAXLL_UNIT_SAMPLES && !wide; k++)
                wide = bitlen(zigzag(e->res[o][k])) > 24;
            if (wide)
                continue;
        }
        /* + 2: the nFixedPredOrder field, absent for an adaptive predictor */
        uint64_t total = code_frame(e, e->res[o], 0, MAX_SEG_LOG2, e->cand) + 2;
        if (total < best) {
            best = total;
            e->order[c] = o;
            memcpy(e->code[c], e->cand, (size_t)nseg * sizeof(e->cand[0]));
            memcpy(e->best_res[c], e->res[o], sizeof(e->best_res[c]));
        }
    }

    /* Adaptive candidates: every order the analysis offers, by exact coded
     * size including the 8 bits per reflection coefficient. An order whose
     * last coefficient quantises to 0 predicts like the order below it. */
    if (e->cfg.max_adapt_order > 0) {
        int idx[MAX_ADAPT];
        const int nord = lpc_analyse(e->x[c], e->cfg.max_adapt_order, idx);
        for (int p = 1; p <= nord; p++) {
            int32_t coeff[MAX_ADAPT];
            if (idx[p - 1] == 0)
                continue;
            lpc_coeffs(idx, p, coeff);
            if (!lpc_residual(e->x[c], coeff, p, e->lres))
                continue;
            uint64_t total = code_frame(e, e->lres, p, MAX_SEG_LOG2, e->cand) + 8 * (uint64_t)p;
            if (total < best) {
                best = total;
                e->order[c] = 0;
                e->adapt[c] = p;
                memcpy(e->refl[c], idx, (size_t)p * sizeof(idx[0]));
                memcpy(e->code[c], e->cand, (size_t)nseg * sizeof(e->cand[0]));
                memcpy(e->best_res[c], e->lres, sizeof(e->best_res[c]));
            }
        }
    }
}

/* Bytes of the band data and its NAVI entries for the codes in `code`. */
static size_t layout_bytes(const dcaxll_enc *e, segcode code[][MAX_NSEG], int seg_log2)
{
    const int nseg = DCAXLL_UNIT_SAMPLES >> seg_log2;
    size_t total = 0, gmax = 0;
    for (int s = 0; s < nseg; s++) {
        size_t bits = s ? 2 : 1;
        for (int c = 0; c < e->cfg.channels; c++)
            bits += code[c][s].bits;
        size_t bytes = (bits + 7) / 8;
        total += bytes;
        if (bytes > gmax)
            gmax = bytes;
    }
    unsigned sbits = bitlen((uint32_t)(gmax - 1));
    if (sbits < (unsigned)e->cfg.min_size_bits)
        sbits = (unsigned)e->cfg.min_size_bits;
    return total + ((size_t)nseg * sbits + 7) / 8;
}

/* Segment search: keeps the predictors and recodes the residuals in 4 and 8
 * segments; the smallest band data wins, fewer segments on a tie. */
static void choose_layout(dcaxll_enc *e)
{
    const int nch = e->cfg.channels;
    size_t best = layout_bytes(e, e->code, MAX_SEG_LOG2);
    e->seg_log2 = MAX_SEG_LOG2;
    if (!e->cfg.seg_search)
        return;
    for (int l = MAX_SEG_LOG2 - 1; l >= MIN_SEG_LOG2; l--) {
        for (int c = 0; c < nch; c++)
            code_frame(e, e->best_res[c], e->adapt[c], l, e->trial[c]);
        size_t bytes = layout_bytes(e, e->trial, l);
        if (bytes < best) {
            best = bytes;
            e->seg_log2 = l;
            memcpy(e->code, e->trial, sizeof(e->code));
        }
    }
}

static unsigned linear_field(int width)
{
    return width ? (unsigned)width - 1 : 0; /* the decoder adds 1 to a non-zero value */
}

static int write_segment(dcaxll_enc *e, int s)
{
    const int nch = e->cfg.channels;
    const int n = 1 << e->seg_log2;
    bw b;
    bw_init(&b, e->seg[s], sizeof(e->seg[s]));
    if (s)
        bw_put(&b, 1, 0);           /* bReuseParams = 0 (H4/H5) */
    bw_put(&b, 1, 0);               /* seg_common = 0: per-channel params */
    for (int c = 0; c < nch; c++) {
        const segcode *sc = &e->code[c][s];
        int rice = sc->type == CODE_RICE || sc->type == CODE_HYBRID;
        bw_put(&b, 1, (uint32_t)rice);
        if (rice) {
            bw_put(&b, 1, sc->type == CODE_HYBRID);
            if (sc->type == CODE_HYBRID)
                bw_put(&b, NABITS, (uint32_t)(sc->hw - 1));
        }
    }
    for (int c = 0; c < nch; c++) {
        const segcode *sc = &e->code[c][s];
        const int linear = sc->type == CODE_LINEAR || sc->type == CODE_ZERO;
        if (s == 0)                 /* part A: the adaptive warm-up samples */
            bw_put(&b, NABITS, linear ? linear_field(sc->pa) : (uint32_t)sc->pa);
        bw_put(&b, NABITS, linear ? linear_field(sc->param) : (uint32_t)sc->param);
    }
    for (int c = 0; c < nch; c++) {
        for (int i = 0; i < n; i++)
            e->u[i] = zigzag(e->best_res[c][s * n + i]);
        if (write_samples(&b, e->u, n, e->seg_log2, &e->code[c][s], (uint32_t)e->cfg.max_unary) < 0)
            return DCAXLL_ERR_INTERNAL;
    }
    bw_align(&b);
    if (b.err)
        return DCAXLL_ERR_INTERNAL;
    /* cross-check against the cost model */
    size_t expect = (s ? 2 : 1);
    for (int c = 0; c < nch; c++)
        expect += e->code[c][s].bits;
    if (b.pos != (expect + 7) / 8)
        return DCAXLL_ERR_INTERNAL;
    e->seg_bytes[s] = b.pos;
    return 0;
}

/* ------------------------------------------------------------------ */
/* Headers                                                             */

/* XLL channel-set sub-header (§4.2). Returns its size B. */
static size_t write_subheader(const dcaxll_enc *e, uint8_t *dst, size_t cap)
{
    const int nch = e->cfg.channels;
    bw b;
    bw_init(&b, dst, cap);
    bw_put(&b, 10, 0);                          /* size-1, patched */
    bw_put(&b, 4, (uint32_t)(nch - 1));
    bw_put(&b, (unsigned)nch, (1u << nch) - 1); /* nResidualChEncode: all original */
    bw_put(&b, 5, 23);                          /* bit resolution 24 */
    bw_put(&b, 5, 23);                          /* storage width 24 */
    bw_put(&b, 4, 12);                          /* 48 kHz */
    bw_put(&b, 2, 0);                           /* nFsInterpolate */
    bw_put(&b, 2, 0);                           /* nReplacementSet */
    bw_put(&b, 1, 1);                           /* bPrimaryChSet */
    bw_put(&b, 1, 0);                           /* bDownmixCoeffCodeEmbedded */
    bw_put(&b, 1, 0);                           /* bHierChSet: 0 as in official single-set streams (1 also decodes) */
    bw_put(&b, 1, 1);                           /* bChMaskEnabled */
    bw_put(&b, CHMASK_BITS, e->lay->ch_mask);   /* per speaker, coded order (§5) */
    bw_put(&b, 1, 0);                           /* bPWChDecorEnabled */
    for (int c = 0; c < nch; c++)
        bw_put(&b, 4, (uint32_t)e->adapt[c]);   /* nAdaptPredOrder */
    for (int c = 0; c < nch; c++)
        if (!e->adapt[c])
            bw_put(&b, 2, (uint32_t)e->order[c]); /* nFixedPredOrder */
    for (int c = 0; c < nch; c++)
        for (int j = 0; j < e->adapt[c]; j++)   /* reflection index, sign in the LSB */
            bw_put(&b, 8, zigzag(e->refl[c][j]));
    bw_align(&b);
    size_t size = b.pos + 2;
    if (b.err || size > cap)
        return 0;
    patch_bits(dst, 0, 10, (uint32_t)(size - 1));
    put_crc(dst + b.pos, dcaxll_crc16(dst, b.pos));
    return size;
}

/* NAVI (§4.3). Returns its size N. */
static size_t write_navi(const dcaxll_enc *e, unsigned sbits, uint8_t *dst, size_t cap)
{
    bw b;
    bw_init(&b, dst, cap);
    for (int s = 0; s < DCAXLL_UNIT_SAMPLES >> e->seg_log2; s++)
        bw_put(&b, sbits, (uint32_t)(e->seg_bytes[s] - 1));
    bw_align(&b);
    if (b.err || b.pos + 2 > cap)
        return 0;
    put_crc(dst + b.pos, dcaxll_crc16(dst, b.pos));
    return b.pos + 2;
}

/* XLL common header (§4.1). Returns its size C. */
static size_t write_common(unsigned fbits, size_t frame_size, unsigned sbits, int seg_log2,
                           uint8_t *dst, size_t cap)
{
    bw b;
    bw_init(&b, dst, cap);
    bw_put(&b, 32, SYNC_XLL);
    bw_put(&b, 4, 0);                          /* version 1 */
    bw_put(&b, 8, 0);                          /* header size-1, patched */
    bw_put(&b, 5, fbits - 1);
    bw_put(&b, fbits, (uint32_t)(frame_size - 1));
    bw_put(&b, 4, 0);                          /* one channel set */
    bw_put(&b, 4, (uint32_t)(FRAME_LOG2 - seg_log2)); /* log2 segments */
    bw_put(&b, 4, (uint32_t)seg_log2);         /* log2 samples per segment */
    bw_put(&b, 5, sbits - 1);
    bw_put(&b, 2, 0);                          /* nBandDataCRCEn */
    bw_put(&b, 1, 0);                          /* bScalableLSBs */
    bw_put(&b, 5, CHMASK_BITS - 1);
    bw_align(&b);
    size_t size = b.pos + 2;
    if (b.err || size > cap)
        return 0;
    patch_bits(dst, 36, 8, (uint32_t)(size - 1));
    put_crc(dst + b.pos, dcaxll_crc16(dst + 4, b.pos - 4));
    return size;
}

/* ExSS header with one asset descriptor (§3). Returns its size H. */
static size_t write_exss(const dcaxll_enc *e, size_t xll_size, uint8_t *dst, size_t cap)
{
    const int official = e->cfg.exss_profile == DCAXLL_EXSS_OFFICIAL;
    const int nch = e->cfg.channels;
    bw b;
    bw_init(&b, dst, cap);
    bw_put(&b, 32, SYNC_EXSS);
    bw_put(&b, 8, 0);                          /* UserDefinedBits */
    bw_put(&b, 2, 0);                          /* nExtSSIndex */
    bw_put(&b, 1, 0);                          /* bHeaderSizeType: short */
    bw_put(&b, 8, 0);                          /* header size-1 (bit 43), patched */
    bw_put(&b, 16, 0);                         /* ExSS size-1 (bit 51), patched */
    bw_put(&b, 1, 1);                          /* bStaticFieldsPresent */
    bw_put(&b, 2, 2);                          /* nuRefClockCode: 48 kHz */
    bw_put(&b, 3, 0);                          /* frame duration 512 */
    bw_put(&b, 1, 0);                          /* bTimeStampFlag */
    bw_put(&b, 3, 0);                          /* presentations-1 */
    bw_put(&b, 3, 0);                          /* assets-1 */
    bw_put(&b, 1, 1);                          /* nuActiveExSSMask */
    bw_put(&b, 8, 1);                          /* nuActiveAssetMask */
    bw_put(&b, 1, 0);                          /* bMixMetadataEnbl */
    bw_put(&b, 16, (uint32_t)(xll_size - 1));  /* nuAssetFsize-1 */

    /* asset descriptor (§3.2) */
    const size_t dpos = bw_bits(&b);
    bw_put(&b, 9, 0);                          /* descriptor size-1, patched */
    bw_put(&b, 3, 0);                          /* nuAssetIndex */
    bw_put(&b, 1, 0);                          /* bAssetTypeDescrPresent */
    bw_put(&b, 1, 0);                          /* bLanguageDescrPresent */
    bw_put(&b, 1, 0);                          /* bInfoTextPresent */
    bw_put(&b, 5, 23);                         /* bit resolution 24 */
    bw_put(&b, 4, 12);                         /* max sample rate 48 kHz */
    bw_put(&b, 8, (uint32_t)(nch - 1));        /* nuTotalNumChs-1 */
    bw_put(&b, 1, 1);                          /* bOne2OneMapChannels2Speakers */
    if (nch > 2)
        bw_put(&b, 1, 0);                      /* bEmbeddedStereoFlag: no downmix */
    bw_put(&b, 1, 1);                          /* bSpkrMaskEnabled */
    bw_put(&b, 2, 1);                          /* 8-bit speaker mask */
    bw_put(&b, 8, e->lay->spkr_mask);          /* pair-based (§5) */
    bw_put(&b, 3, 0);                          /* nuNumSpkrRemapSets */
    bw_put(&b, 1, 0);                          /* bDRCCoefPresent */
    bw_put(&b, 1, 0);                          /* bDialNormPresent */
    bw_put(&b, 2, 0);                          /* nuCodingMode 0 */
    bw_put(&b, 12, official ? 0x201 : 0x200);  /* nuCoreExtensionMask */
    bw_put(&b, 16, (uint32_t)(xll_size - 1));  /* nuExSSXLLFsize-1 */
    if (official) {
        bw_put(&b, 1, 1);                      /* bExSSXLLSyncPresent */
        bw_put(&b, 4, 0);                      /* nuPeakBRCntrlBuffSzkB */
        bw_put(&b, 5, 0);                      /* nuBitsInitDecDly-1 */
        bw_put(&b, 1, 0);                      /* nuInitLLDecDlyFrames */
        bw_put(&b, 16, 0);                     /* nuExSSXLLSyncOffset */
    } else {
        bw_put(&b, 1, 0);
    }
    bw_put(&b, 3, 0);                          /* nuDTSHDStreamID */
    bw_put(&b, 1, 0);                          /* bDecodeAssetInSecondaryDecoder */
    bw_put(&b, 1, 0);                          /* bDRCMetadataRev2Present */
    size_t dbits = bw_bits(&b) - dpos;
    size_t dbytes = (dbits + 7) / 8;
    if (official)
        dbytes = (dbytes + 3) & ~(size_t)3;     /* 16 bytes */
    bw_zeros(&b, (uint32_t)(dbytes * 8 - dbits));

    bw_put(&b, 1, 1);                          /* bBcCorePresent */
    bw_put(&b, 2, 0);                          /* nuBcCoreExtSSIndex */
    bw_put(&b, 3, 0);                          /* nuBcCoreAssetIndex */
    bw_align(&b);
    const size_t target = official ? 36 : 0;
    while ((b.pos + 2) % 4 || b.pos + 2 < target)
        bw_put(&b, 8, 0);
    const size_t size = b.pos + 2;
    if (b.err || size > cap)
        return 0;
    patch_bits(dst, dpos, 9, (uint32_t)(dbytes - 1));
    patch_bits(dst, 43, 8, (uint32_t)(size - 1));
    patch_bits(dst, 51, 16, (uint32_t)(size + xll_size - 1));
    put_crc(dst + b.pos, dcaxll_crc16(dst + 5, b.pos - 5));
    return size;
}

long dcaxll_core_frame_size(const uint8_t *core, size_t core_size)
{
    if (!core || core_size < 16)
        return DCAXLL_ERR_CORE;
    if (read_bits(core, 0, 32) != SYNC_CORE)
        return DCAXLL_ERR_CORE;
    long fsize = (long)read_bits(core, 46, 14) + 1;
    if (fsize < 96 || (size_t)fsize > core_size)
        return DCAXLL_ERR_CORE;
    return fsize;
}

/* ------------------------------------------------------------------ */

long dcaxll_enc_encode_unit(dcaxll_enc *e, const int32_t *const pcm[],
                             const uint8_t *core, size_t core_size,
                             uint8_t *out, size_t out_cap,
                             dcaxll_unit_info *info)
{
    if (!e || !pcm || !out)
        return DCAXLL_ERR_ARG;
    const int nch = e->cfg.channels;
    for (int c = 0; c < nch; c++)
        if (!pcm[c])
            return DCAXLL_ERR_ARG;

    /* core frame (§2) */
    long fsize = dcaxll_core_frame_size(core, core_size);
    if (fsize < 0)
        return fsize;
    uint32_t amode = read_bits(core, 60, 6), sfreq = read_bits(core, 66, 4);
    uint32_t nblks = read_bits(core, 39, 7), lff = read_bits(core, 85, 2);
    /* 48 kHz, 512 samples ((NBLKS + 1) * 32), channel mode and LFE flag of
     * the configured layout */
    if (sfreq != 13 || amode != e->lay->amode || nblks != 15 || lff != e->lay->lff)
        return DCAXLL_ERR_CORE_FMT;
    const size_t core_out = ((size_t)fsize + 3) & ~(size_t)3;

    /* input in coded order, clamped to 24 bits (T15) */
    int clipped = 0;
    for (int c = 0; c < nch; c++) {
        const int32_t *in = pcm[e->lay->src[c]];
        for (int i = 0; i < DCAXLL_UNIT_SAMPLES; i++) {
            int32_t v = in[i];
            if (v > 8388607) { v = 8388607; clipped++; }
            else if (v < -8388608) { v = -8388608; clipped++; }
            e->x[c][i] = v;
        }
    }

    for (int c = 0; c < nch; c++)
        analyse_channel(e, c);
    choose_layout(e);
    const int nseg = DCAXLL_UNIT_SAMPLES >> e->seg_log2;
    size_t gmax = 0, segs = 0;
    for (int s = 0; s < nseg; s++) {
        int r = write_segment(e, s);
        if (r < 0)
            return r;
        segs += e->seg_bytes[s];
        if (e->seg_bytes[s] > gmax)
            gmax = e->seg_bytes[s];
    }

    /* sizes (§4.7) */
    const unsigned minbits = (unsigned)e->cfg.min_size_bits;
    unsigned sbits = bitlen((uint32_t)(gmax - 1));
    if (sbits < minbits)
        sbits = minbits;

    /* sub-header: 45 + 125 * nch bits at most (order 15), plus the CRC */
    uint8_t sub[8 + 16 * DCAXLL_MAX_CHANNELS], navi[32], hdr[32];
    size_t B = write_subheader(e, sub, sizeof(sub));
    size_t N = write_navi(e, sbits, navi, sizeof(navi));
    if (!B || !N)
        return DCAXLL_ERR_INTERNAL;
    const size_t body = B + N + segs;

    unsigned fbits = minbits;
    size_t C, L;
    for (;;) {
        C = write_common(fbits, 1, sbits, e->seg_log2, hdr, sizeof(hdr));
        if (!C)
            return DCAXLL_ERR_INTERNAL;
        L = (C + body + 3) & ~(size_t)3;
        unsigned need = bitlen((uint32_t)(L - 1));
        if (need <= fbits)
            break;
        fbits = need;
    }
    if (L > 65535 - 64)
        return DCAXLL_ERR_INTERNAL;
    C = write_common(fbits, L, sbits, e->seg_log2, hdr, sizeof(hdr));

    /* assemble */
    uint8_t exss[64];
    size_t H = write_exss(e, L, exss, sizeof(exss));
    if (!H)
        return DCAXLL_ERR_INTERNAL;
    const size_t total = core_out + H + L;
    if (total > out_cap)
        return DCAXLL_ERR_SPACE;

    uint8_t *p = out;
    memcpy(p, core, (size_t)fsize);
    memset(p + fsize, 0, core_out - (size_t)fsize);
    /* Core header: CHIST = 1 (bits 93-94) and PCMR = 6 (24-bit source, bits
     * 95-97) as official encoders write them; FFmpeg's dcaenc writes 0/0.
     * Only without a header CRC (CPF, bit 38 = 0): with CPF = 1 the fields
     * move by 16 bits and the CRC would have to be redone. */
    if (e->cfg.patch_core_header && read_bits(p, 38, 1) == 0) {
        patch_bits(p, 93, 2, 1);
        patch_bits(p, 95, 3, 6);
    }
    p += core_out;
    memcpy(p, exss, H); p += H;
    memcpy(p, hdr, C); p += C;
    memcpy(p, sub, B); p += B;
    memcpy(p, navi, N); p += N;
    for (int s = 0; s < nseg; s++) {
        memcpy(p, e->seg[s], e->seg_bytes[s]);
        p += e->seg_bytes[s];
    }
    memset(p, 0, (size_t)(out + total - p));   /* DWORD padding (T17: zeros) */

    if (info) {
        memset(info, 0, sizeof(*info));
        info->core_bytes = core_out;
        info->exss_bytes = H;
        info->xll_bytes = L;
        info->clipped = clipped;
        info->nseg = nseg;
        for (int c = 0; c < nch; c++) {       /* indexed by the caller's channel */
            const int ch = e->lay->src[c];
            info->fixed_order[ch] = e->order[c];
            info->adapt_order[ch] = e->adapt[c];
            for (int s = 0; s < nseg; s++) {
                info->code[s][ch] = e->code[c][s].type;
                info->param[s][ch] = e->code[c][s].param;
            }
        }
    }
    return (long)total;
}
