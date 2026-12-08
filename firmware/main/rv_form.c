#include "rv_form.h"
#include <string.h>

static int hexval(char c)
{
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

bool rv_form_get(const char *body, const char *key, char *out, size_t out_len)
{
    size_t klen = strlen(key);
    const char *p = body;
    while (p && *p) {
        if (strncmp(p, key, klen) == 0 && p[klen] == '=') {
            size_t n = 0;
            for (p += klen + 1; *p && *p != '&'; p++) {
                int c = (unsigned char)*p;
                if (c == '+') c = ' ';
                else if (c == '%') {
                    int hi = hexval(p[1]);
                    int lo = hi < 0 ? -1 : hexval(p[2]);
                    if (lo < 0) return false;
                    c = hi * 16 + lo;
                    p += 2;
                }
                if (c == 0 || n + 1 >= out_len) return false;
                out[n++] = (char)c;
            }
            out[n] = '\0';
            return true;
        }
        p = strchr(p, '&');
        if (p) p++;
    }
    return false;
}
