/* application/x-www-form-urlencoded field extraction. */
#pragma once
#include <stdbool.h>
#include <stddef.h>

/* Decodes field `key` into out (NUL terminated). Returns false if the field is
 * missing, too long, or malformed. */
bool rv_form_get(const char *body, const char *key, char *out, size_t out_len);
