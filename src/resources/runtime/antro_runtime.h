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

#include <stddef.h>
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

/* @INFO: What a piece of memory holds, which says where its references are */
enum { ANTRO_KIND_STR, ANTRO_KIND_ARR, ANTRO_KIND_ELEMENTS, ANTRO_KIND_OBJECT, ANTRO_KIND_ERR };

/*
 * @INFO: What stands in front of every value on the heap. `count` says how many
 * references there are. The compiler inserts the code that counts them.
 *
 * A negative count marks what is never freed: parts of the program itself, 
 * global constants and actors.
 *
 * With actors there is more, for going back to the state before a message.
 *
 * @NOTE: `LlvmIRComposer` depends on the places of `stamp` and `count`.
 */
typedef struct AntroBlock {
#if ANTRO_ACTORS
    void *shadow;       /* the state cache: the content after the last message that went well */
    uint64_t stamp;     /* the message that made or last changed the block */
    uint64_t *marks;    /* for a large block: a bit for every section that changed */
#endif
    int64_t size;
    int32_t count;
    uint16_t place;       /* how far the block is from the start of its chunk, divided by 16 */
    int8_t elementTag;    /* only for the elements of an array */
    uint8_t kind : 4;
    uint8_t isDoomed : 1; /* waits for the end of the message to be freed */
} AntroBlock;

#define ANTRO_BLOCK(value) ((AntroBlock *) (value) - 1)

typedef struct AntroChunk AntroChunk;

/* @INFO: Chunks that belong together, but to no arena yet: the copies in a message that is on its way. */
typedef struct AntroParcel {
    AntroChunk *first, *last;
} AntroParcel;

/*
 * @INFO: An arena is the memory of one actor, or of `begin`. New values go to 
 * the end of its newest chunk. Only one core uses an arena at a time, so that
 * nothing here needs a lock; when an actor moves, its arena moves with it.
 *
 *   - `own` are the chunks for new values; the first one is the newest. A place
 *     that is freed goes to the list for its size.
 *   - `loose` are chunks for one large value each, and those that came with the
 *     message that the actor works on now.
 *
 * A chunk goes as soon as nothing in it is used. The newest one starts from 
 * the front instead.
 */
typedef struct AntroArena {
    AntroChunk *own;
    AntroChunk *loose;
    void **places;          /* @HINT: only there when something was freed before the rest */
    uint64_t filled;        /* a bit for every list that is not empty */
    int32_t arrived;        /* how many chunks came with messages */
    AntroParcel outgoing;   /* copies for the message that is made now */
} AntroArena;

/* @HINT: The arena of what runs now */
extern ANTRO_LOCAL AntroArena *antro_arena;

/* @HINT: The error that is currently panicking, or NULL */
extern ANTRO_LOCAL AntroErr *antro_panicking;

/* @HINT: The number of the message that the running actor works on, or 0 outside actors */
extern ANTRO_LOCAL uint64_t antro_message;

/* @HINT: How many calls and loop turns are left before the fibre lets others run */
extern ANTRO_LOCAL int32_t antro_budget;

void antro_start(int32_t argc, char **argv);
void antro_stop(void);
void antro_leave_core(void);
int32_t antro_run(void (*setUp)(void), int32_t (*begin)(void));
void *antro_new(int64_t size, int kind);
void *antro_alloc_block(int64_t size);
void antro_stack_drop(void *value);
void *antro_copy(void *from, int32_t tag);
void antro_copy_any(AntroAny *value);
void *antro_clone(void *from, int32_t tag);
void antro_clone_any(AntroAny *value);
void *antro_own(void *value, int32_t tag);
void antro_own_any(AntroAny *value);
void antro_free_block(AntroBlock *block);
void *antro_new_outgoing(int64_t size, int kind);
AntroParcel antro_seal(void);
void antro_adopt(AntroParcel *parcel);
void antro_settle_arrived(void);
void antro_drop_parcel(AntroParcel *parcel);
void antro_drop_arena(void);
void antro_keep_constants(AntroArena *arena);
void antro_empty_constants(AntroArena *arena); /* @HINT: only with `ANTRO_CHECK_COUNTS` */
int64_t antro_count_values(const AntroArena *arena);
void antro_destroy(void *value);
AntroStr *antro_str_new(const char *data, int64_t length);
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

/*
 * @INFO: The rules for ownership. They hold for every function here:
 *
 *   - what a function gets still belongs to the caller
 *   - what a function returns, or writes through `AntroErr **`, belongs to the caller
 *   - the exceptions take over what they get: `antro_panic`, `antro_arr_push` 
 *     and storing a value in memory
 */
static inline void antro_retain(const void *value) {
    if (value != NULL && ANTRO_BLOCK(value)->count >= 0) ANTRO_BLOCK(value)->count++;
}

static inline void antro_release(void *value) {
    if (value == NULL || ANTRO_BLOCK(value)->count < 0) return;
#ifdef ANTRO_CHECK_COUNTS
    if (ANTRO_BLOCK(value)->count == 0) __builtin_trap();
#endif
    if (--ANTRO_BLOCK(value)->count == 0) antro_destroy(value);
}

/* @INFO: A place that holds a reference: a pointer, or an `AntroAny` that may have one. */
typedef void (*AntroVisitor)(void *place, int isAny, void *data);
void antro_visit(const AntroBlock *block, char *content, int64_t from, int64_t to, AntroVisitor visit, void *data);

static inline void *antro_reference(const void *place, int isAny) {
    if (!isAny) return *(void *const *) place;
    const AntroAny *value = place;
    return value->tag >= ANTRO_TAG_STR ? (void *) (intptr_t) value->bits : NULL;
}

#if ANTRO_ACTORS

/* @INFO: Defined in `antro_actors.c` */
void antro_touch(void *block, int64_t from, int64_t length);
int antro_doom(AntroBlock *block);
int antro_offload(void (*work)(void *), void *data);
int antro_fiber_sleep(int64_t milliseconds);
#define ANTRO_TOUCH(block, from, length) antro_touch(block, from, length)

#else

#define ANTRO_TOUCH(block, from, length) ((void) 0)

#endif

#endif
