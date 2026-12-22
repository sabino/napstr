#pragma once
// Call on a background thread with the app-private storage directory.
// Return value is UTF-8 JSON. Free it once with napstr_free.
char *napstr_call(const char *root, const char *request);
void napstr_free(char *response);
