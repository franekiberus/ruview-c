#include "rv_frame.h"
#include <string.h>

static void put_le(uint8_t *p, uint32_t v, int n)
{
    for (int i = 0; i < n; i++) p[i] = (uint8_t)(v >> (8 * i));
}

size_t rv_frame_build(const rv_sample_t *s, uint8_t node_id, uint32_t seq,
                      uint8_t *out, size_t out_len)
{
    if (!s || !out || s->len < 2 || s->len > RV_MAX_IQ || (s->len & 1) ||
        out_len < (size_t)RV_HEADER_SIZE + s->len) {
        return 0;
    }
    uint32_t freq = 0;
    if (s->channel >= 1 && s->channel <= 13) freq = 2412 + (s->channel - 1) * 5;
    else if (s->channel == 14) freq = 2484;

    put_le(out, 0xC5110001u, 4);
    out[4] = node_id;
    out[5] = 1;                          /* ESP32-C3: one RX antenna */
    put_le(out + 6, s->len / 2, 2);
    put_le(out + 8, freq, 4);
    put_le(out + 12, seq, 4);
    out[16] = (uint8_t)s->rssi;
    out[17] = (uint8_t)s->noise_floor;
    out[18] = 0;                         /* PPDU: legacy/HT */
    out[19] = 0;
    memcpy(out + RV_HEADER_SIZE, s->iq, s->len);
    if (s->first_word_invalid) {         /* hardware artefact, zero it */
        memset(out + RV_HEADER_SIZE, 0, s->len < 4 ? s->len : 4);
        out[19] |= 0x20;
    }
    return RV_HEADER_SIZE + s->len;
}
