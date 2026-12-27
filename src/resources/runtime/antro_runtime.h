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

/*
 * @INFO: `antroc` sets this for programs that start actors. Every core then has
 * a thread of its own, and what belongs to the fibre that runs is thread-local.
 */
#ifndef ANTRO_ACTORS
#define ANTRO_ACTORS 0
#endif

#if ANTRO_ACTORS
#define ANTRO_LOCAL _Thread_local
#else
#define ANTRO_LOCAL
#endif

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

/* @INFO: A field that needs a copy of its own when the value goes to another actor. The tag is -1 for `.any`. */
typedef struct AntroField {
    int64_t offset;
    int64_t tag;
} AntroField;

/* @NOTE: Written by `LlvmIRComposer.typeInfo`. Change both together. */
typedef struct AntroType {
    const AntroStr *name;
    int64_t size;
    const AntroField *fields;
    int32_t fieldCount;
    int32_t isActor; /* @HINT: the second word of such an object is its actor, or NULL */
} AntroType;

/* @INFO: What every struct, enum and object starts with */
typedef struct AntroObject {
    const AntroType *type;
    void *actor; /* @HINT: only there when `type->isActor` is set */
} AntroObject;

typedef struct AntroEnum {
    const AntroType *type;
    int64_t index;
    int64_t value;
    const AntroStr *itemName;
} AntroEnum;

/*
 * @INFO: What stands in front of everything that can change, in programs with 
 * actors. It lets an actor go back to the state it had before a message.
 *
 * @NOTE: `LlvmIRComposer.STAMP_OFFSET` depends on the size and on `stamp`.
 */
typedef struct AntroBlock {
    void *shadow;    /* the state cache: the content after the last message that went well */
    uint64_t stamp;  /* the message that made or last changed the block */
    int64_t size;
    uint64_t *marks; /* for a large block: a bit for every section that changed */
} AntroBlock;

/* @HINT: The error that is currently panicking, or NULL */
extern ANTRO_LOCAL AntroErr *antro_panicking;

/* @HINT: The number of the message that the running actor works on, or 0 outside actors */
extern ANTRO_LOCAL uint64_t antro_message;

/* @HINT: How many calls and loop turns are left before the fibre lets others run */
extern ANTRO_LOCAL int32_t antro_budget;

void antro_start(int32_t argc, char **argv);
void antro_stop(void);
int32_t antro_run(void (*setUp)(void), int32_t (*begin)(void));
void *antro_alloc(int64_t size);
void *antro_alloc_block(int64_t size);
void antro_out_of_memory(void);
int64_t antro_monotonic(void);
void antro_report_error(const char *title, AntroErr *error);

AntroErr *antro_error_new(const AntroStr *message);
void antro_eject(AntroErr *error, AntroErr *cause, AntroStr *note);
void antro_panic(AntroErr *error);
void antro_panic_text(const char *message);
AntroErr *antro_take_panic(void);
int32_t antro_report(AntroErr *panic, AntroErr *error);

AntroArr *antro_arr_new(int32_t elementSize, int32_t elementTag, int64_t maximum, int64_t length);
void *antro_arr_at(AntroArr *array, int64_t position, const char *where);

AntroStr *antro_to_str(const AntroAny *value);

#if ANTRO_ACTORS

/* @INFO: Defined in `antro_actors.c` */
void antro_touch(void *block, int64_t from, int64_t length);
int antro_offload(void (*work)(void *), void *data);
int antro_fiber_sleep(int64_t milliseconds);
#define ANTRO_TOUCH(block, from, length) antro_touch(block, from, length)

#else

#define ANTRO_TOUCH(block, from, length) ((void) 0)

#endif

#endif
