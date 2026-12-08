/* RuView ADR-018 raw CSI frame (magic 0xC5110001, 20-byte header). */
#pragma once
#include <stddef.h>
#include <stdint.h>

#define RV_HEADER_SIZE 20
#define RV_MAX_IQ      384

typedef struct {
    int8_t   rssi;
    int8_t   noise_floor;
    uint8_t  channel;
    uint8_t  first_word_invalid;
    uint16_t len;
    int8_t   iq[RV_MAX_IQ];
} rv_sample_t;

/* Returns frame length, or 0 if the sample is invalid or out_len too small. */
size_t rv_frame_build(const rv_sample_t *s, uint8_t node_id, uint32_t seq,
                      uint8_t *out, size_t out_len);
