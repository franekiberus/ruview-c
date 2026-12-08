#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "rv_frame.h"
#include "rv_form.h"

int main(int argc, char **argv)
{
    static rv_sample_t s = { .rssi = -57, .noise_floor = -95, .channel = 6,
                             .first_word_invalid = 1, .len = 128 };
    for (int i = 0; i < 128; i++) s.iq[i] = (int8_t)(i - 64);
    uint8_t f[RV_HEADER_SIZE + RV_MAX_IQ];
    size_t n = rv_frame_build(&s, 7, 0x01020304, f, sizeof(f));
    assert(n == 148 && f[0] == 0x01 && f[3] == 0xC5 && f[6] == 64 && f[19] == 0x20);
    assert(f[20] == 0 && f[23] == 0 && f[24] == (uint8_t)(4 - 64));
    assert(rv_frame_build(&s, 7, 0, f, 100) == 0);
    s.len = 3;   assert(rv_frame_build(&s, 7, 0, f, sizeof(f)) == 0);
    s.len = 386; assert(rv_frame_build(&s, 7, 0, f, sizeof(f)) == 0);

    char v[8];
    assert(rv_form_get("a=1&ssid=My+%26x", "ssid", v, sizeof(v)) && !strcmp(v, "My &x"));
    assert(rv_form_get("pass=&a=1", "pass", v, sizeof(v)) && !v[0]);
    assert(!rv_form_get("xssid=1", "ssid", v, sizeof(v)));
    assert(!rv_form_get("a=12345678", "a", v, sizeof(v)));
    assert(!rv_form_get("a=%4", "a", v, sizeof(v)));
    assert(!rv_form_get("a=%", "a", v, sizeof(v)));
    assert(!rv_form_get("a=%00", "a", v, sizeof(v)));

    if (argc > 1) {
        FILE *o = fopen(argv[1], "wb");
        assert(o && fwrite(f, 1, 148, o) == 148);
        fclose(o);
    }
    puts("C: OK");
    return 0;
}
