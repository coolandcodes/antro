/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/*
 * @INFO: The C runtime that every compiled Antro program is linked with.
 * Generated code calls these functions directly, so their signatures only use 
 * pointers, 32/64-bit integers and doubles, which every C ABI passes the same way.
 */
#ifndef ANTRO_RUNTIME_H
#define ANTRO_RUNTIME_H

#include <stdint.h>

/* @NOTE: The order is shared with `TypePiece.Kind` in the compiler. Change both together. */
enum {
    ANTRO_TAG_NIL, ANTRO_TAG_BOOL, ANTRO_TAG_CHAR, ANTRO_TAG_UINT8, ANTRO_TAG_UINT16, ANTRO_TAG_UINT32,
    ANTRO_TAG_INT, ANTRO_TAG_LONG, ANTRO_TAG_UINT64, ANTRO_TAG_FLOAT, ANTRO_TAG_DOUBLE,
    ANTRO_TAG_STR, ANTRO_TAG_ARR, ANTRO_TAG_STRUCT, ANTRO_TAG_ENUM, ANTRO_TAG_ERR
};

typedef struct AntroStr {
    int64_t length;
    char data[]; /* @HINT: always followed by a '\0' that `length` does not count */
} AntroStr;

typedef struct AntroArr {
    int64_t length;
    int64_t capacity;
    int64_t maximum; /* @HINT: -1 when the array can grow without a limit */
    int32_t elementSize;
    int32_t elementTag;
    char *data;
} AntroArr;

/* @INFO: A value whose type is only known at runtime. Pointers and doubles are stored as their bits. */
typedef struct AntroAny {
    int64_t tag;
    int64_t bits;
} AntroAny;

typedef struct AntroErr {
    AntroStr *message;
    struct AntroErr *cause;
    AntroStr *note; /* @HINT: the text in `"note", call: f() -> eject_on error` */
    int32_t ejected;
} AntroErr;

/* @INFO: What every struct and enum value starts with */
typedef struct AntroObject {
    const AntroStr *typeName;
} AntroObject;

typedef struct AntroEnum {
    const AntroStr *typeName;
    int64_t index;
    int64_t value;
    const AntroStr *itemName;
} AntroEnum;

/* @HINT: The error that is currently panicking, or NULL */
extern AntroErr *antro_panicking;

void antro_start(int32_t argc, char **argv);
void antro_stop(void);
void *antro_alloc(int64_t size);

AntroErr *antro_error_new(const AntroStr *message);
void antro_eject(AntroErr *error, AntroErr *cause, AntroStr *note);
void antro_panic(AntroErr *error);
void antro_panic_text(const char *message);
AntroErr *antro_take_panic(void);
int32_t antro_report(AntroErr *panic, AntroErr *error);

AntroArr *antro_arr_new(int32_t elementSize, int32_t elementTag, int64_t maximum, int64_t length);
void *antro_arr_at(AntroArr *array, int64_t position, const char *where);

AntroStr *antro_to_str(const AntroAny *value);

#endif
