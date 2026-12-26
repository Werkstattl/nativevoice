// SPDX-License-Identifier: GPL-3.0-or-later
// Standalone UTF-8 filter. Usage: ipa DATA_DIRECTORY VOICE
// Each input line yields one line of stressed IPA with ^ tying multi-letter phones.
#include <espeak-ng/speak_lib.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, argv[1], 0);
    if (espeak_SetVoiceByName(argv[2]) != EE_OK) return 3;

    const int mode = espeakPHONEMES_IPA | espeakPHONEMES_TIE | ('^' << 8);
    char *line = NULL;
    size_t size = 0;
    while (getline(&line, &size, stdin) >= 0) {
        line[strcspn(line, "\r\n")] = '\0';
        const void *text = line;
        int written = 0;
        while (text && *(const char *)text) {
            const void *start = text;
            const char *ipa = espeak_TextToPhonemes(&text, espeakCHARS_UTF8, mode);
            if (!ipa || start == text) return 4;
            if (*ipa) {
                if (written) putchar(' ');
                fputs(ipa, stdout);
                written = 1;
            }
        }
        putchar('\n');
        fflush(stdout);
    }
    free(line);
    espeak_Terminate();
    return ferror(stdin) || ferror(stdout);
}
