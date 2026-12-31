/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

#if !defined(_WIN32) && !defined(__APPLE__)
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE
#endif

#include "antro_runtime.h"

#include <errno.h>
#include <inttypes.h>
#include <math.h>
#include <stdarg.h>
#include <stdio.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef _WIN32
#include <windows.h>
#endif

/* ============================
   Memory
   ============================ */

typedef enum Mode { OWN, ARRIVED, LARGE } Mode;

/* @INFO: Values stand one after the other in a chunk, right after this header. */
struct AntroChunk {
    AntroChunk *next;
    AntroChunk **link;  /* what points here */
    uint32_t used, space;
    int32_t live;       /* how many values are used */
    int32_t listed;     /* how many free places are in the lists of the arena */
    uint8_t mode;
    uint8_t sizeIndex;
};

/* @INFO: What a free place holds. It has to leave its list when the chunk goes. */
typedef struct Place {
    struct Place *next;
    struct Place **link;
} Place;

#define CHUNK_HEADER ((sizeof(AntroChunk) + 15) & ~(size_t) 15)
#define CHUNK_SIZES 4
#define SPARE_CHUNKS 64     /* @HINT: how many of each size a core keeps for later */
#define MANY_ARRIVED 32
#define KIND_FREE 15        /* what the header of a free place says */
#define KIND_LISTED 14      /* the same for one that is in the lists of the arena */

#ifdef ANTRO_CHECK_COUNTS
#define SIZE_CLASSES 0 /* @HINT: let the memory checkers see every single value */
#else
#define SIZE_CLASSES 63
#endif

/* @HINT: An actor with little state gets by with little memory; one that needs more gets larger chunks */
static const uint32_t chunkSizes[CHUNK_SIZES] = { 512, 2048, 8192, 32768 };

static ANTRO_LOCAL AntroChunk *spareChunks[CHUNK_SIZES];
static ANTRO_LOCAL int32_t spareCounts[CHUNK_SIZES];
ANTRO_LOCAL AntroArena *antro_arena = NULL;

void antro_out_of_memory(void) {
    fputs("fatal: out of memory\n", stderr);
    exit(3);
}

static size_t space_of(int64_t size) {
    if (size < (int64_t) sizeof(Place)) size = (int64_t) sizeof(Place); /* @HINT: there has to be room for it once the value is gone */
    return (sizeof(AntroBlock) + (size_t) size + 15) & ~(size_t) 15;
}

static AntroChunk *chunk_of(AntroBlock *block) {
    return (AntroChunk *) ((char *) block - (size_t) block->place * 16);
}

static AntroChunk *new_chunk(int sizeIndex, size_t needed) {
    while (sizeIndex < CHUNK_SIZES - 1 && chunkSizes[sizeIndex] < CHUNK_HEADER + needed) sizeIndex++;
    AntroChunk *chunk = spareChunks[sizeIndex];
    if (chunk != NULL) {
        spareChunks[sizeIndex] = chunk->next;
        spareCounts[sizeIndex]--;
    } else {
        chunk = malloc(chunkSizes[sizeIndex]);
        if (chunk == NULL) antro_out_of_memory();
    }
    chunk->next = NULL;
    chunk->link = NULL;
    chunk->used = CHUNK_HEADER;
    chunk->space = chunkSizes[sizeIndex];
    chunk->live = 0;
    chunk->listed = 0;
    chunk->sizeIndex = (uint8_t) sizeIndex;
    return chunk;
}

static void free_chunk(AntroChunk *chunk) {
    if (chunk->mode == LARGE || spareCounts[chunk->sizeIndex] >= SPARE_CHUNKS) {
        free(chunk);
        return;
    }
    chunk->next = spareChunks[chunk->sizeIndex];
    spareChunks[chunk->sizeIndex] = chunk;
    spareCounts[chunk->sizeIndex]++;
}

static void free_chunks(AntroChunk *chunk) {
    while (chunk != NULL) {
        AntroChunk *next = chunk->next;
        free_chunk(chunk);
        chunk = next;
    }
}

static void add_chunk(AntroChunk **list, AntroChunk *chunk) {
    chunk->next = *list;
    chunk->link = list;
    if (chunk->next != NULL) chunk->next->link = &chunk->next;
    *list = chunk;
}

static void remove_chunk(AntroChunk *chunk) {
    *chunk->link = chunk->next;
    if (chunk->next != NULL) chunk->next->link = chunk->link;
    if (chunk->mode == ARRIVED) antro_arena->arrived--;
}

/* Let the arena use a place again for a value of the same size. */
static void add_place(AntroArena *arena, AntroChunk *chunk, AntroBlock *block) {
    size_t sizeClass = space_of(block->size) / 16;
    if (arena->places == NULL) {
        arena->places = calloc(SIZE_CLASSES + 1, sizeof(void *));
        if (arena->places == NULL) antro_out_of_memory();
    }
    Place *place = (Place *) (block + 1), **list = (Place **) &arena->places[sizeClass];
    place->next = *list;
    place->link = list;
    if (place->next != NULL) place->next->link = &place->next;
    *list = place;
    arena->filled |= UINT64_C(1) << sizeClass;
    chunk->listed++;
}

static void remove_place(AntroArena *arena, AntroChunk *chunk, AntroBlock *block) {
    Place *place = (Place *) (block + 1);
    *place->link = place->next;
    if (place->next != NULL) place->next->link = place->link;
    size_t sizeClass = space_of(block->size) / 16;
    if (arena->places[sizeClass] == NULL) arena->filled &= ~(UINT64_C(1) << sizeClass);
    chunk->listed--;
}

/* Nothing in a chunk is used any more. */
static void empty_chunk(AntroArena *arena, AntroChunk *chunk) {
    for (size_t place = CHUNK_HEADER; chunk->listed > 0;) {
        AntroBlock *block = (AntroBlock *) ((char *) chunk + place);
        place += space_of(block->size);
        if (block->kind == KIND_LISTED) remove_place(arena, chunk, block);
    }
    if (chunk == arena->own) {
        chunk->used = CHUNK_HEADER;
        return;
    }
    remove_chunk(chunk);
    free_chunk(chunk);
}

/* @HINT: Sizes are small and always a multiple of 16, so this is faster than a call of `memset` */
static inline void clear_block(AntroBlock *block, size_t total) {
    uint64_t *word = (uint64_t *) block, *end = (uint64_t *) ((char *) block + total);
    do {
        word[0] = 0;
        word[1] = 0;
#ifdef __clang__
        __asm__ volatile("" : : "r"(word)); /* @HINT: or clang turns the loop into that call again */
#endif
        word += 2;
    } while (word < end);
}

/* The next place in a chunk that has enough space left. */
static AntroBlock *place_in(AntroChunk *chunk, size_t total) {
    AntroBlock *block = (AntroBlock *) ((char *) chunk + chunk->used);
    clear_block(block, total);
    block->place = (uint16_t) (chunk->used / 16);
    chunk->used += (uint32_t) total;
    return block;
}

static AntroChunk *new_large(size_t total) {
    AntroChunk *chunk = calloc(1, CHUNK_HEADER + total);
    if (chunk == NULL) antro_out_of_memory();
    chunk->mode = LARGE;
    chunk->live = 1;
    ((AntroBlock *) ((char *) chunk + CHUNK_HEADER))->place = CHUNK_HEADER / 16;
    return chunk;
}

static void *finish_block(AntroBlock *block, int64_t size, int kind) {
    block->size = size;
    block->count = 1;
    block->kind = (uint8_t) (kind & 15);
#if ANTRO_ACTORS
    block->stamp = antro_message;
#endif
    return block + 1;
}

/* Memory for a value, filled with zeros. The caller has the only reference to it. */
void *antro_new(int64_t size, int kind) {
    if (size < 0 || (uint64_t) size > SIZE_MAX / 4) antro_out_of_memory();
    size_t total = space_of(size), sizeClass = total / 16;
    AntroArena *arena = antro_arena;
    AntroBlock *block;

    if (sizeClass > SIZE_CLASSES) {
        AntroChunk *chunk = new_large(total);
        add_chunk(&arena->loose, chunk);
        return finish_block((AntroBlock *) ((char *) chunk + CHUNK_HEADER), size, kind);
    }
    AntroChunk *chunk;
    if (arena->filled >> sizeClass & 1) {
        block = (AntroBlock *) arena->places[sizeClass] - 1;
        chunk = chunk_of(block);
        uint16_t place = block->place;
        remove_place(arena, chunk, block);
        clear_block(block, total);
        block->place = place;
    } else {
        chunk = arena->own;
        if (chunk == NULL || chunk->space - chunk->used < total) {
            chunk = new_chunk(chunk == NULL ? 0 : chunk->sizeIndex + 1 < CHUNK_SIZES ? chunk->sizeIndex + 1 : CHUNK_SIZES - 1, total);
            chunk->mode = OWN;
            add_chunk(&arena->own, chunk);
            /* @HINT: The one before stayed only because it was the newest */
            if (chunk->next != NULL && chunk->next->live == 0) empty_chunk(arena, chunk->next);
        }
        block = place_in(chunk, total);
    }
    chunk->live++;
    return finish_block(block, size, kind);
}

/* The same for a value that goes to another actor. Its memory goes along with the message. */
void *antro_new_outgoing(int64_t size, int kind) {
    size_t total = space_of(size);
    AntroParcel *parcel = &antro_arena->outgoing;
    AntroChunk *chunk = parcel->last;
    AntroBlock *block;

    if (total / 16 > SIZE_CLASSES) {
        /* @HINT: In front, because the last one is the one that gets the next small value */
        chunk = new_large(total);
        chunk->next = parcel->first;
        parcel->first = chunk;
        if (parcel->last == NULL) parcel->last = chunk;
        return finish_block((AntroBlock *) ((char *) chunk + CHUNK_HEADER), size, kind);
    }
    if (chunk == NULL || chunk->mode == LARGE || chunk->space - chunk->used < total) {
        int isFirst = chunk == NULL || chunk->mode == LARGE;
        AntroChunk *more = new_chunk(isFirst ? 0 : chunk->sizeIndex + 1 < CHUNK_SIZES ? chunk->sizeIndex + 1 : CHUNK_SIZES - 1, total);
        more->mode = ARRIVED;
        if (chunk == NULL) parcel->first = more; else chunk->next = more;
        parcel->last = more;
        chunk = more;
    }
    block = place_in(chunk, total);
    chunk->live++;
    return finish_block(block, size, kind);
}

/* Memory for a struct, an enum or an object. */
void *antro_alloc_block(int64_t size) {
    return antro_new(size, ANTRO_KIND_OBJECT);
}

void antro_free_block(AntroBlock *block) {
#if ANTRO_ACTORS
    if (block->shadow != NULL) antro_free_block(ANTRO_BLOCK(block->shadow));
    if (block->marks != NULL) antro_free_block(ANTRO_BLOCK(block->marks));
#endif
    AntroChunk *chunk = chunk_of(block);
    block->kind = KIND_FREE;
    if (--chunk->live == 0) {
        empty_chunk(antro_arena, chunk);
    } else if (chunk->mode == OWN) {
        block->kind = KIND_LISTED;
        add_place(antro_arena, chunk, block);
    }
}

/* The copies for a message are complete. */
AntroParcel antro_seal(void) {
    AntroParcel parcel = antro_arena->outgoing;
    antro_arena->outgoing = (AntroParcel) { NULL, NULL };
    return parcel;
}

/* What came with a message belongs to this arena now. */
void antro_adopt(AntroParcel *parcel) {
    if (antro_arena->arrived >= MANY_ARRIVED) antro_settle_arrived();
    AntroChunk *chunk = parcel->first;
    while (chunk != NULL) {
        AntroChunk *next = chunk->next;
        add_chunk(&antro_arena->loose, chunk);
        if (chunk->mode == ARRIVED) antro_arena->arrived++;
        chunk = next;
    }
    *parcel = (AntroParcel) { NULL, NULL };
}

/* 
 * Something from a message is still used after it. Turn its chunk into one of
 * the arena's own, so that the places around it can be used too.
 */
void antro_settle_arrived(void) {
    AntroArena *arena = antro_arena;
    for (AntroChunk *chunk = arena->loose, *next; chunk != NULL && arena->arrived > 0; chunk = next) {
        next = chunk->next;
        if (chunk->mode != ARRIVED) continue;
        remove_chunk(chunk);
        chunk->mode = OWN;
        for (size_t place = CHUNK_HEADER; place < chunk->used;) {
            AntroBlock *block = (AntroBlock *) ((char *) chunk + place);
            place += space_of(block->size);
            if (block->kind != KIND_FREE) continue;
            block->kind = KIND_LISTED;
            add_place(arena, chunk, block);
        }
        /* @HINT: The newest chunk stays in front, unless there is none */
        add_chunk(arena->own == NULL ? &arena->own : &arena->own->next, chunk);
    }
}

void antro_drop_parcel(AntroParcel *parcel) {
    free_chunks(parcel->first);
    *parcel = (AntroParcel) { NULL, NULL };
}

/* Free everything in the arena at once, without looking at the values. */
void antro_drop_arena(void) {
    AntroArena *arena = antro_arena;
    free_chunks(arena->own);
    free_chunks(arena->loose);
    antro_drop_parcel(&arena->outgoing);
    free(arena->places);
    memset(arena, 0, sizeof(AntroArena));
}

/* The values of global constants stay until the program ends, and every core may read them, so nobody counts. */
void antro_keep_constants(AntroArena *arena) {
    for (int turn = 0; turn < 2; turn++) {
        for (AntroChunk *chunk = turn == 0 ? arena->own : arena->loose; chunk != NULL; chunk = chunk->next) {
            size_t place = CHUNK_HEADER;
            do {
                AntroBlock *block = (AntroBlock *) ((char *) chunk + place);
                if (place < chunk->used || chunk->mode == LARGE) block->count = -1;
                place += space_of(block->size);
            } while (place < chunk->used);
        }
    }
}

#ifdef ANTRO_CHECK_COUNTS
static void drop_reference(void *place, int isAny, void *data);

/* Let go of what the program put into global constants, for the check at the end. */
void antro_empty_constants(AntroArena *arena) {
    for (AntroChunk *chunk = arena->loose; chunk != NULL; chunk = chunk->next) {
        AntroBlock *block = (AntroBlock *) ((char *) chunk + CHUNK_HEADER);
        antro_visit(block, (char *) (block + 1), 0, block->size, drop_reference, NULL);
    }
}
#endif

int64_t antro_count_values(const AntroArena *arena) {
    int64_t total = 0;
    for (const AntroChunk *chunk = arena->own; chunk != NULL; chunk = chunk->next) total += chunk->live;
    for (const AntroChunk *chunk = arena->loose; chunk != NULL; chunk = chunk->next) total += chunk->live;
    return total;
}

/* ============================
   Reference counting
   ============================ */

/*
 * Go to every place between `from` and `to` that can hold a reference. 
 *
 * content: the value itself, or the copy of it in the state cache.
 */
void antro_visit(const AntroBlock *block, char *content, int64_t from, int64_t to, AntroVisitor visit, void *data) {
    switch (block->kind) {
        case ANTRO_KIND_ARR: visit(content + offsetof(AntroArr, data), 0, data); break;
        case ANTRO_KIND_ERR:
            visit(content + offsetof(AntroErr, message), 0, data);
            visit(content + offsetof(AntroErr, cause), 0, data);
            visit(content + offsetof(AntroErr, note), 0, data);
            break;
        case ANTRO_KIND_ELEMENTS: {
            int isAny = block->elementTag == -1;
            if (!isAny && block->elementTag < ANTRO_TAG_STR) break;
            int64_t size = isAny ? (int64_t) sizeof(AntroAny) : (int64_t) sizeof(void *);
            for (int64_t place = from; place + size <= to; place += size) visit(content + place, isAny, data);
            break;
        }
        case ANTRO_KIND_OBJECT: {
            const AntroType *type = ((const AntroObject *) (block + 1))->type;
            for (int32_t index = 0; type != NULL && index < type->fieldCount; index++) {
                const AntroField *field = &type->fields[index];
                if (field->offset >= from && field->offset < to) visit(content + field->offset, field->tag == -1, data);
            }
            break;
        }
        default: break;
    }
}

/* @HINT: A list, because a long chain of values would use up the stack */
static ANTRO_LOCAL void **unused = NULL;
static ANTRO_LOCAL size_t unusedCount = 0, unusedSpace = 0;
static ANTRO_LOCAL int isDestroying = 0;

static void add_unused(void *value) {
    if (unusedCount == unusedSpace) {
        unusedSpace = unusedSpace == 0 ? 64 : unusedSpace * 2;
        unused = realloc(unused, unusedSpace * sizeof(void *));
        if (unused == NULL) antro_out_of_memory();
    }
    unused[unusedCount++] = value;
}

static void drop_reference(void *place, int isAny, void *data) {
    (void) data;
    antro_release(antro_reference(place, isAny));
}

/* The last reference to a value is gone: free it, and everything that only it used. */
void antro_destroy(void *value) {
#if ANTRO_ACTORS
    if (antro_doom(ANTRO_BLOCK(value))) return;
#endif
    AntroBlock *first = ANTRO_BLOCK(value);
    int isAlone = first->kind == ANTRO_KIND_STR || (first->kind == ANTRO_KIND_OBJECT && ((AntroObject *) value)->type != NULL
        && ((AntroObject *) value)->type->fieldCount == 0);
    if (isAlone) { /* @HINT: it refers to nothing else */
        antro_free_block(ANTRO_BLOCK(value));
        return;
    }
    add_unused(value);
    if (isDestroying) return;

    isDestroying = 1;
    while (unusedCount > 0) {
        void *next = unused[--unusedCount];
        AntroBlock *block = ANTRO_BLOCK(next);
        antro_visit(block, next, 0, block->size, drop_reference, NULL);
        antro_free_block(block);
    }
    isDestroying = 0;
}

static AntroStr *str_alloc(int64_t length) {
    AntroStr *text = antro_new((int64_t) sizeof(AntroStr) + length + 1, ANTRO_KIND_STR);
    text->length = length;
    return text;
}

static AntroStr *str_from(const char *data, int64_t length) {
    AntroStr *text = str_alloc(length);
    if (length > 0) memcpy(text->data, data, (size_t) length);
    return text;
}

AntroStr *antro_str_new(const char *data, int64_t length) {
    return str_from(data, length);
}

static AntroStr *str_format(const char *format, ...) {
    va_list arguments, again;
    va_start(arguments, format);
    va_copy(again, arguments);
    int length = vsnprintf(NULL, 0, format, arguments);
    va_end(arguments);
    AntroStr *text = str_alloc(length < 0 ? 0 : length);
    if (length > 0) vsnprintf(text->data, (size_t) length + 1, format, again);
    va_end(again);
    return text;
}

/* ============================
   Start and stop
   ============================ */

static int32_t argumentCount = 0;
static char **argumentValues = NULL;

/* @HINT: xorshift64*; good enough for games and sampling, never for secrets */
static ANTRO_LOCAL uint64_t randomState = 0;

void antro_start(int32_t argc, char **argv) {
    argumentCount = argc;
    argumentValues = argv;
}

/* ============================
   Copies
   ============================ */

/*
 * @INFO: Two kinds of copies: those for another actor go into the memory of a
 * message, and those that stay are new values of this actor. A copy has the
 * same shape as the original, also when values in it refer to each other.
 */

typedef struct Copied {
    const void *from;
    void *to;
    int64_t tag;
} Copied;

typedef struct Copies {
    Copied *items;
    int32_t *table; /* @HINT: positions in `items` plus one, found by the address */
    int32_t count, space;
    int isLocal;    /* whether the copy stays with this actor */
    Copied few[16];
} Copies;

static uint32_t slot_of(const Copies *copies, const void *from) {
    uint32_t mask = (uint32_t) copies->space * 2 - 1;
    uint32_t slot = (uint32_t) (((uint64_t) (uintptr_t) from >> 4) * UINT64_C(0x9E3779B97F4A7C15) >> 32) & mask;
    while (copies->table[slot] != 0 && copies->items[copies->table[slot] - 1].from != from) slot = (slot + 1) & mask;
    return slot;
}

static void grow_copies(Copies *copies) {
    int32_t space = copies->space * 2;
    Copied *items = malloc((size_t) space * sizeof(Copied));
    if (items == NULL) antro_out_of_memory();
    memcpy(items, copies->items, (size_t) copies->count * sizeof(Copied));
    if (copies->items != copies->few) free(copies->items);
    free(copies->table);
    copies->items = items;
    copies->space = space;
    copies->table = calloc((size_t) space * 2, sizeof(int32_t));
    if (copies->table == NULL) antro_out_of_memory();
    for (int32_t index = 0; index < copies->count; index++) copies->table[slot_of(copies, items[index].from)] = index + 1;
}

static void *copy_block(const Copies *copies, const void *from) {
    const AntroBlock *source = ANTRO_BLOCK(from);
    int64_t size = source->size;
    AntroBlock *block = ANTRO_BLOCK(copies->isLocal ? antro_new(size, source->kind) : antro_new_outgoing(size, source->kind));
    block->elementTag = source->elementTag;
#if ANTRO_ACTORS
    if (!copies->isLocal) block->stamp = 0; /* @HINT: belongs to no message yet, so the first change to it is noted */
#endif
    memcpy(block + 1, from, (size_t) size);
    return block + 1;
}

/* Copy one value without what it points to, and put it on the list to finish it later. The caller gets a reference. */
static void *copy_one(Copies *copies, void *from, int64_t tag) {
    if (from == NULL) return NULL;
    if (tag == ANTRO_TAG_STR) {
        /* @HINT: Strings never change, but their count does. Those that are part of the program have none. */
        const AntroStr *text = from;
        if (ANTRO_BLOCK(from)->count < 0) return from;
        if (copies->isLocal) {
            antro_retain(from);
            return from;
        }
        return copy_block(copies, text);
    }
#if ANTRO_ACTORS
    if (tag == ANTRO_TAG_STRUCT) {
        const AntroObject *object = from;
        if (object->type->isActor && object->actor != NULL) return from; /* an actor goes by its address */
    }
#endif

    if (copies->table != NULL) {
        int32_t known = copies->table[slot_of(copies, from)];
        if (known != 0) {
            antro_retain(copies->items[known - 1].to);
            return copies->items[known - 1].to;
        }
    } else {
        for (int32_t index = 0; index < copies->count; index++) {
            if (copies->items[index].from != from) continue;
            antro_retain(copies->items[index].to);
            return copies->items[index].to;
        }
    }
    if (copies->count == copies->space) grow_copies(copies);

    void *to = copy_block(copies, from);
    copies->items[copies->count++] = (Copied) { from, to, tag };
    if (copies->table != NULL) copies->table[slot_of(copies, from)] = copies->count;
    return to;
}

static void copy_field(Copies *copies, void *place, int64_t tag) {
    if (tag == -1) {
        AntroAny *value = place;
        if (value->tag >= ANTRO_TAG_STR) value->bits = (int64_t) (intptr_t) copy_one(copies, (void *) (intptr_t) value->bits, value->tag);
    } else {
        *(void **) place = copy_one(copies, *(void **) place, tag);
    }
}

static void *copy_all(void *from, int64_t tag, int isLocal) {
    Copies copies;
    copies.isLocal = isLocal;
    copies.items = copies.few;
    copies.table = NULL;
    copies.count = 0;
    copies.space = 16;
    void *result = copy_one(&copies, from, tag);

    for (int32_t index = 0; index < copies.count; index++) {
        Copied item = copies.items[index];
        if (item.tag == ANTRO_TAG_ARR) {
            AntroArr *array = item.to;
            array->data = copy_block(&copies, array->data);
            int32_t element = array->elementTag;
            if (element != -1 && element < ANTRO_TAG_STR) continue;
            for (int64_t position = 0; position < array->length; position++) {
                copy_field(&copies, array->data + position * array->elementSize, element);
            }
        } else if (item.tag == ANTRO_TAG_ERR) {
            AntroErr *error = item.to;
            error->message = copy_one(&copies, error->message, ANTRO_TAG_STR);
            error->note = copy_one(&copies, error->note, ANTRO_TAG_STR);
            error->cause = copy_one(&copies, error->cause, ANTRO_TAG_ERR);
        } else {
            const AntroType *type = ((AntroObject *) item.to)->type;
            for (int32_t field = 0; field < type->fieldCount; field++) {
                copy_field(&copies, (char *) item.to + type->fields[field].offset, type->fields[field].tag);
            }
        }
    }
    if (copies.items != copies.few) free(copies.items);
    free(copies.table);
    return result;
}

void *antro_copy(void *from, int32_t tag) {
    return copy_all(from, tag, 0);
}

void antro_copy_any(AntroAny *value) {
    if (value->tag >= ANTRO_TAG_STR) value->bits = (int64_t) (intptr_t) copy_all((void *) (intptr_t) value->bits, value->tag, 0);
}

/* A copy that the caller can change without changing the original. */
void *antro_clone(void *from, int32_t tag) {
    return copy_all(from, tag, 1);
}

void antro_clone_any(AntroAny *value) {
    if (value->tag >= ANTRO_TAG_STR) value->bits = (int64_t) (intptr_t) copy_all((void *) (intptr_t) value->bits, value->tag, 1);
}

/*
 * One more reference to something that came in as an argument. When that is (a
 * part of) a global constant, which must never change, it is a copy instead.
 */
void *antro_own(void *value, int32_t tag) {
    if (value != NULL && ANTRO_BLOCK(value)->count < 0) return copy_all(value, tag, 1);
    antro_retain(value);
    return value;
}

void antro_own_any(AntroAny *value) {
    if (value->tag >= ANTRO_TAG_STR) value->bits = (int64_t) (intptr_t) antro_own((void *) (intptr_t) value->bits, (int32_t) value->tag);
}

/* Give back what a core kept for later. */
void antro_leave_core(void) {
    for (int index = 0; index < CHUNK_SIZES; index++) {
        while (spareChunks[index] != NULL) {
            AntroChunk *next = spareChunks[index]->next;
            free(spareChunks[index]);
            spareChunks[index] = next;
        }
        spareCounts[index] = 0;
    }
    free(unused);
    unused = NULL;
    unusedSpace = 0;
}

void antro_stop(void) {
    fflush(stdout);
    antro_leave_core();
}

#if !ANTRO_ACTORS

/* Run a program: give the global constants their value, and then run `begin`. */
int32_t antro_run(void (*setUp)(void), int32_t (*begin)(void)) {
    static AntroArena constantArena, mainArena;
    antro_arena = &constantArena;
    setUp();
    antro_keep_constants(antro_arena);
    AntroErr *panic = antro_take_panic();
    if (panic == NULL) antro_arena = &mainArena;
    int32_t code = panic != NULL ? antro_report(panic, NULL) : begin();
#ifdef ANTRO_CHECK_COUNTS
    antro_empty_constants(&constantArena);
    int64_t left = antro_count_values(antro_arena);
    if (panic == NULL && left != 0) fprintf(stderr, "check: %" PRId64 " values are left\n", left);
#endif
    antro_drop_arena();
    antro_arena = &constantArena;
    antro_drop_arena();
    antro_stop();
    return code;
}

/* @INFO: Without actors nothing can wait or be interrupted, so regions and yields have nothing to do. */
int32_t antro_region_depth(void) { return 0; }
void antro_region_reset(int32_t depth) { (void) depth; }
void antro_region_enter(void) { }
void antro_region_leave(void) { }
void antro_yield_now(void) { }

#endif

/* ============================
   Errors and panics
   ============================ */

ANTRO_LOCAL AntroErr *antro_panicking = NULL;
ANTRO_LOCAL uint64_t antro_message = 0;
ANTRO_LOCAL int32_t antro_budget = 0;

/* @HINT: Takes over the message, unlike `antro_error_new` */
static AntroErr *error_text(AntroStr *message) {
    AntroErr *error = antro_new(sizeof(AntroErr), ANTRO_KIND_ERR);
    error->message = message;
    return error;
}

AntroErr *antro_error_new(const AntroStr *message) {
    antro_retain(message);
    return error_text((AntroStr *) message);
}

/* Mark an error as ejected and link the error that led to it. */
void antro_eject(AntroErr *error, AntroErr *cause, AntroStr *note) {
    ANTRO_TOUCH(error, 0, sizeof(AntroErr));
    error->ejected = 1;
    if (note != NULL) {
        antro_retain(note);
        antro_release(error->note);
        error->note = note;
    }

    /* @HINT: Ejecting an error that is already part of the chain must not turn the chain into a loop */
    for (AntroErr *link = cause; link != NULL; link = link->cause) {
        if (link == error) return;
    }
    if (cause != NULL) {
        antro_retain(cause);
        antro_release(error->cause);
        error->cause = cause;
    }
}

void antro_panic(AntroErr *error) {
    antro_release(antro_panicking);
    antro_panicking = error;
}

/* Let the function that made the call deal with a panic. The optimizer knows that this never starts one. */
void antro_panic_again(AntroErr *error) {
    antro_panicking = error;
}

void antro_panic_text(const char *message) {
    antro_panic(error_text(str_from(message, (int64_t) strlen(message))));
}

AntroErr *antro_take_panic(void) {
    AntroErr *error = antro_panicking;
    antro_panicking = NULL;
    return error;
}

void antro_report_error(const char *title, AntroErr *error) {
    fprintf(stderr, "%s: ", title);
    for (; error != NULL; error = error->cause) {
        if (error->note != NULL) fprintf(stderr, "%s: ", error->note->data);
        fprintf(stderr, "%s\n", error->message->data);
        if (error->cause != NULL) fputs("  caused by: ", stderr);
    }
}

/* Report what `begin` could not deal with, and give the exit code for it. */
int32_t antro_report(AntroErr *panic, AntroErr *error) {
    fflush(stdout);
    if (panic != NULL) {
        antro_report_error("panic", panic);
        return 2;
    }
    if (error != NULL) {
        antro_report_error("error", error);
        return 1;
    }
    return 0;
}

AntroStr *antro_err_message(const AntroErr *error) {
    antro_retain(error->message);
    return error->message;
}

int32_t antro_err_is_ejected(const AntroErr *error) {
    return error->ejected;
}

/* The message of the error that led to this one; the text is empty when there is none. */
AntroStr *antro_err_cause(const AntroErr *error) {
    return error->cause != NULL ? antro_err_message(error->cause) : str_from("", 0);
}

AntroArr *antro_err_unwrap(AntroErr *error) {
    int64_t length = 0;
    for (AntroErr *link = error; link != NULL; link = link->cause) length++;

    AntroArr *chain = antro_arr_new(sizeof(AntroErr *), ANTRO_TAG_ERR, -1, length);
    int64_t position = 0;
    for (AntroErr *link = error; link != NULL; link = link->cause) {
        antro_retain(link);
        ((AntroErr **) chain->data)[position++] = link;
    }
    return chain;
}

/* ============================
   Values of a runtime type
   ============================ */

static double any_double(const AntroAny *value) {
    double number;
    memcpy(&number, &value->bits, sizeof number);
    return number;
}

static int is_floating(int64_t tag) {
    return tag == ANTRO_TAG_FLOAT || tag == ANTRO_TAG_DOUBLE;
}

static int is_number(int64_t tag) {
    return tag >= ANTRO_TAG_CHAR && tag <= ANTRO_TAG_DOUBLE;
}

static const char *tag_name(int64_t tag) {
    static const char *const names[] = {
        "nil", "bool", "char", "uint8", "uint16", "uint32", "int", "long", "uint64", "float", "double",
        "str", "arr", "struct", "enum", "Err"
    };
    return tag >= 0 && tag <= ANTRO_TAG_ERR ? names[tag] : "unknown";
}

static double any_number(const AntroAny *value) {
    if (is_floating(value->tag)) return any_double(value);
    return value->tag == ANTRO_TAG_UINT64 ? (double) (uint64_t) value->bits : (double) value->bits;
}

static AntroStr *double_to_str(double number) {
    /* @HINT: The shortest form that reads back as the same number, so 0.1 is not 0.10000000000000001 */
    if (isnan(number)) return str_from("nan", 3); /* @HINT: without the sign, which depends on the processor */
    char text[40];
    for (int precision = 6; precision <= 17; precision++) {
        snprintf(text, sizeof text, "%.*g", precision, number);
        if (strtod(text, NULL) == number) break;
    }
    if (isfinite(number) && strpbrk(text, ".e") == NULL) strcat(text, ".0");
    return str_from(text, (int64_t) strlen(text));
}

static AntroStr *arr_to_str(const AntroArr *array);
static AntroAny arr_box(const AntroArr *array, int64_t position);

AntroStr *antro_to_str(const AntroAny *value) {
    switch (value->tag) {
        case ANTRO_TAG_NIL: return str_from("null", 4);
        case ANTRO_TAG_BOOL: return value->bits ? str_from("true", 4) : str_from("false", 5);
        case ANTRO_TAG_CHAR: {
            char letter = (char) value->bits;
            return str_from(&letter, 1);
        }
        case ANTRO_TAG_UINT64: return str_format("%" PRIu64, (uint64_t) value->bits);
        case ANTRO_TAG_FLOAT: {
            char text[40];
            float number = (float) any_double(value);
            if (isnan(number)) return str_from("nan", 3);
            for (int precision = 6; precision <= 9; precision++) {
                snprintf(text, sizeof text, "%.*g", precision, (double) number);
                if (strtof(text, NULL) == number) break;
            }
            if (isfinite(number) && strpbrk(text, ".e") == NULL) strcat(text, ".0");
            return str_from(text, (int64_t) strlen(text));
        }
        case ANTRO_TAG_DOUBLE: return double_to_str(any_double(value));
        case ANTRO_TAG_STR:
            if (value->bits == 0) return str_from("null", 4);
            antro_retain((AntroStr *) (intptr_t) value->bits);
            return (AntroStr *) (intptr_t) value->bits;
        case ANTRO_TAG_ARR: return arr_to_str((const AntroArr *) (intptr_t) value->bits);
        case ANTRO_TAG_STRUCT: {
            const AntroObject *object = (const AntroObject *) (intptr_t) value->bits;
            return object == NULL ? str_from("null", 4) : str_format("%s[...]", object->type->name->data);
        }
        case ANTRO_TAG_ENUM: {
            const AntroEnum *item = (const AntroEnum *) (intptr_t) value->bits;
            return item == NULL ? str_from("null", 4) : str_format("%s:%s", item->type->name->data, item->itemName->data);
        }
        case ANTRO_TAG_ERR: return value->bits == 0 ? str_from("null", 4) : antro_err_message((const AntroErr *) (intptr_t) value->bits);
        default: return str_format("%" PRId64, value->bits);
    }
}

static int str_equal(const AntroStr *left, const AntroStr *right) {
    return left->length == right->length && memcmp(left->data, right->data, (size_t) left->length) == 0;
}

/* Negative, zero or positive, as in `memcmp`. */
int32_t antro_str_compare(const AntroStr *left, const AntroStr *right) {
    int64_t shared = left->length < right->length ? left->length : right->length;
    int order = memcmp(left->data, right->data, (size_t) shared);
    if (order != 0) return order < 0 ? -1 : 1;
    return left->length == right->length ? 0 : left->length < right->length ? -1 : 1;
}

/* Compare as numbers without losing digits of large whole numbers. 2 means "not comparable" (NaN). */
static int compare_numbers(const AntroAny *left, const AntroAny *right) {
    if (is_floating(left->tag) || is_floating(right->tag)) {
        double a = any_number(left), b = any_number(right);
        return a < b ? -1 : a > b ? 1 : a == b ? 0 : 2;
    }
    int leftHuge = left->tag == ANTRO_TAG_UINT64 && left->bits < 0;
    int rightHuge = right->tag == ANTRO_TAG_UINT64 && right->bits < 0;
    if (leftHuge != rightHuge) return leftHuge ? 1 : -1;
    return left->bits < right->bits ? -1 : left->bits > right->bits;
}

int32_t antro_any_equal(const AntroAny *left, const AntroAny *right, int32_t strict) {
    if (strict && left->tag != right->tag) return 0;
    if (is_number(left->tag) && is_number(right->tag)) return compare_numbers(left, right) == 0;
    if (left->tag != right->tag) {
        /* @HINT: An empty reference and `null` are the same thing */
        return (left->tag == ANTRO_TAG_NIL && right->tag >= ANTRO_TAG_STR && right->bits == 0)
            || (right->tag == ANTRO_TAG_NIL && left->tag >= ANTRO_TAG_STR && left->bits == 0);
    }
    if (left->tag == ANTRO_TAG_STR) {
        return str_equal((const AntroStr *) (intptr_t) left->bits, (const AntroStr *) (intptr_t) right->bits);
    }
    if (left->tag == ANTRO_TAG_ENUM && left->bits != 0 && right->bits != 0) {
        const AntroEnum *a = (const AntroEnum *) (intptr_t) left->bits;
        const AntroEnum *b = (const AntroEnum *) (intptr_t) right->bits;
        return a->type->name == b->type->name && a->index == b->index;
    }
    return left->bits == right->bits;
}

/* Values that are equal get the same number, whatever their types are. It is never negative. */
int32_t antro_any_hash(const AntroAny *value) {
    uint64_t hash = (uint64_t) value->bits;
    if (is_floating(value->tag)) {
        double number = any_double(value);
        if (number >= -9007199254740992.0 && number <= 9007199254740992.0 && number == (double) (int64_t) number) {
            hash = (uint64_t) (int64_t) number;
        }
    } else if (value->tag == ANTRO_TAG_STR && value->bits != 0) {
        const AntroStr *text = (const AntroStr *) (intptr_t) value->bits;
        hash = 14695981039346656037ULL;
        for (int64_t index = 0; index < text->length; index++) hash = (hash ^ (uint8_t) text->data[index]) * 1099511628211ULL;
    } else if (value->tag == ANTRO_TAG_ENUM && value->bits != 0) {
        hash = (uint64_t) ((const AntroEnum *) (intptr_t) value->bits)->index;
    } else if (value->tag > ANTRO_TAG_STR && value->bits != 0) {
        antro_panic(error_text(str_format("a value of type %s cannot be a key", tag_name(value->tag))));
        return 0;
    }
    hash ^= hash >> 33; /* @HINT: mix the high bits into the low ones, because a table only looks at a few */
    hash *= 0xff51afd7ed558ccdULL;
    hash ^= hash >> 33;
    return (int32_t) (hash & 0x7fffffff);
}

/* operator: 0 `<`, 1 `<=`, 2 `>`, 3 `>=` */
int32_t antro_any_compare(const AntroAny *left, const AntroAny *right, int32_t operator) {
    int order;
    if (is_number(left->tag) && is_number(right->tag)) {
        order = compare_numbers(left, right);
        if (order == 2) return 0;
    } else if (left->tag == ANTRO_TAG_STR && right->tag == ANTRO_TAG_STR) {
        order = antro_str_compare((const AntroStr *) (intptr_t) left->bits, (const AntroStr *) (intptr_t) right->bits);
    } else {
        antro_panic(error_text(str_format("cannot compare .%s with .%s", tag_name(left->tag), tag_name(right->tag))));
        return 0;
    }
    switch (operator) {
        case 0: return order < 0;
        case 1: return order <= 0;
        case 2: return order > 0;
        default: return order >= 0;
    }
}

AntroStr *antro_str_concat(const AntroStr *left, const AntroStr *right) {
    AntroStr *text = str_alloc(left->length + right->length);
    memcpy(text->data, left->data, (size_t) left->length);
    memcpy(text->data + left->length, right->data, (size_t) right->length);
    return text;
}

static void any_set_double(AntroAny *out, double number) {
    out->tag = ANTRO_TAG_DOUBLE;
    memcpy(&out->bits, &number, sizeof number);
}

/* operator: '+', '-', '*', '/', '%', '&', '|', 'l' (shift left), 'r' (shift right) */
void antro_any_binary(AntroAny *out, const AntroAny *left, const AntroAny *right, int32_t operator) {
    out->tag = ANTRO_TAG_NIL;
    out->bits = 0;

    if (operator == '+' && (left->tag == ANTRO_TAG_STR || right->tag == ANTRO_TAG_STR)) {
        out->tag = ANTRO_TAG_STR;
        AntroStr *a = antro_to_str(left), *b = antro_to_str(right);
        out->bits = (int64_t) (intptr_t) antro_str_concat(a, b);
        antro_release(a);
        antro_release(b);
        return;
    }
    if (!is_number(left->tag) || !is_number(right->tag)) {
        antro_panic(error_text(str_format(
            "cannot use this operator on .%s and .%s", tag_name(left->tag), tag_name(right->tag)
        )));
        return;
    }

    if (is_floating(left->tag) || is_floating(right->tag)) {
        double a = any_number(left), b = any_number(right);
        switch (operator) {
            case '+': any_set_double(out, a + b); return;
            case '-': any_set_double(out, a - b); return;
            case '*': any_set_double(out, a * b); return;
            case '/': any_set_double(out, a / b); return;
            case '%': any_set_double(out, fmod(a, b)); return;
            default: antro_panic_text("bitwise operators need whole numbers"); return;
        }
    }

    /* @HINT: Work on unsigned bits, where overflow wraps instead of being undefined */
    uint64_t a = (uint64_t) left->bits, b = (uint64_t) right->bits;
    int isUnsigned = left->tag == ANTRO_TAG_UINT64 || right->tag == ANTRO_TAG_UINT64;
    uint64_t result = 0;

    if ((operator == '/' || operator == '%') && b == 0) {
        antro_panic_text("division by zero");
        return;
    }
    switch (operator) {
        case '+': result = a + b; break;
        case '-': result = a - b; break;
        case '*': result = a * b; break;
        case '/': result = isUnsigned ? a / b : b == UINT64_MAX ? 0 - a : (uint64_t) ((int64_t) a / (int64_t) b); break;
        case '%': result = isUnsigned ? a % b : b == UINT64_MAX ? 0 : (uint64_t) ((int64_t) a % (int64_t) b); break;
        case '&': result = a & b; break;
        case '|': result = a | b; break;
        case 'l': result = a << (b & 63); break;
        default: result = isUnsigned ? a >> (b & 63) : (uint64_t) ((int64_t) a >> (b & 63)); break;
    }

    out->bits = (int64_t) result;
    out->tag = isUnsigned ? ANTRO_TAG_UINT64
        : left->tag == ANTRO_TAG_LONG || right->tag == ANTRO_TAG_LONG
            || out->bits < INT32_MIN || out->bits > INT32_MAX ? ANTRO_TAG_LONG : ANTRO_TAG_INT;
}

static void wrong_type(const AntroAny *value, const char *expected) {
    antro_panic(error_text(str_format("expected .%s but found .%s", expected, tag_name(value->tag))));
}

/* Take a whole number out of a value, checking that it fits in the type with this tag. */
int64_t antro_any_to_integer(const AntroAny *value, int32_t tag) {
    if (tag == ANTRO_TAG_BOOL) {
        if (value->tag != ANTRO_TAG_BOOL) wrong_type(value, "bool");
        return value->bits;
    }
    if (!is_number(value->tag) || is_floating(value->tag)) {
        wrong_type(value, tag_name(tag));
        return 0;
    }

    int64_t number = value->bits;
    int huge = value->tag == ANTRO_TAG_UINT64 && number < 0;
    int fits;
    switch (tag) {
        case ANTRO_TAG_CHAR: fits = !huge && number >= INT8_MIN && number <= INT8_MAX; break;
        case ANTRO_TAG_UINT8: fits = number >= 0 && number <= UINT8_MAX; break;
        case ANTRO_TAG_UINT16: fits = number >= 0 && number <= UINT16_MAX; break;
        case ANTRO_TAG_UINT32: fits = number >= 0 && number <= UINT32_MAX; break;
        case ANTRO_TAG_INT: fits = !huge && number >= INT32_MIN && number <= INT32_MAX; break;
        case ANTRO_TAG_UINT64: fits = huge || number >= 0; break;
        default: fits = !huge; break;
    }
    if (!fits) {
        AntroStr *text = antro_to_str(value);
        antro_panic(error_text(str_format("%s does not fit in .%s", text->data, tag_name(tag))));
        antro_release(text);
        return 0;
    }
    return number;
}

double antro_any_to_double(const AntroAny *value) {
    if (!is_number(value->tag)) {
        wrong_type(value, "double");
        return 0;
    }
    return any_number(value);
}

/* `typeName` is only given for structs and enums, whose names are unique objects. */
void *antro_any_to_pointer(const AntroAny *value, int32_t tag, const AntroStr *typeName, int32_t elementTag, int32_t nullable) {
    void *pointer = (void *) (intptr_t) value->bits;
    if (value->tag == ANTRO_TAG_NIL && nullable) return NULL;

    int matches = value->tag == tag && (pointer != NULL || nullable);
    if (matches && pointer != NULL && typeName != NULL) matches = ((AntroObject *) pointer)->type->name == typeName;
    if (matches && pointer != NULL && tag == ANTRO_TAG_ARR) matches = ((AntroArr *) pointer)->elementTag == elementTag;
    if (!matches) {
        wrong_type(value, typeName != NULL ? typeName->data : tag_name(tag));
        return NULL;
    }
    return pointer;
}

/* Whether a value matches a `match` pattern. `typeName` can be NULL and `index` can be -1 to match anything. */
int32_t antro_any_is(const AntroAny *value, int32_t tag, const AntroStr *typeName, int64_t index, int32_t elementTag) {
    const void *pointer = (const void *) (intptr_t) value->bits;
    if (tag == ANTRO_TAG_NIL) return value->tag == ANTRO_TAG_NIL || (value->tag >= ANTRO_TAG_STR && pointer == NULL);
    if (value->tag != tag) return 0;
    if (tag < ANTRO_TAG_STR) return 1;
    if (pointer == NULL) return 0;
    if (typeName != NULL && ((const AntroObject *) pointer)->type->name != typeName) return 0;
    if (index >= 0 && ((const AntroEnum *) pointer)->index != index) return 0;
    return tag != ANTRO_TAG_ARR || ((const AntroArr *) pointer)->elementTag == elementTag;
}

/* kind: 0 a number, 1 a pointer, 2 a struct, 3 an array */
void antro_any_require(const AntroAny *value, int32_t kind) {
    static const char *const names[] = { "anynumber", "anypointer", "anystruct", "anyarray" };
    int matches = kind == 0 ? is_number(value->tag)
        : kind == 1 ? value->tag >= ANTRO_TAG_STR || value->tag == ANTRO_TAG_NIL
        : kind == 2 ? value->tag == ANTRO_TAG_STRUCT
        : value->tag == ANTRO_TAG_ARR;
    if (!matches) wrong_type(value, names[kind]);
}

/* ============================
   Arrays
   ============================ */

/* @HINT: Places without an element are always zero, so all of them can be visited */
static char *new_elements(int64_t capacity, int32_t elementSize, int32_t elementTag) {
    if (capacity > INT64_MAX / 32) antro_out_of_memory();
    char *data = antro_new(capacity * elementSize, ANTRO_KIND_ELEMENTS);
    ANTRO_BLOCK(data)->elementTag = (int8_t) elementTag;
    return data;
}

static void add_reference(void *place, int isAny, void *data) {
    (void) data;
    antro_retain(antro_reference(place, isAny));
}

AntroArr *antro_arr_new(int32_t elementSize, int32_t elementTag, int64_t maximum, int64_t length) {
    AntroArr *array = antro_new(sizeof(AntroArr), ANTRO_KIND_ARR);
    array->elementSize = elementSize;
    array->elementTag = elementTag;
    array->maximum = maximum;
    array->length = length;
    array->capacity = length;
    array->data = new_elements(length, elementSize, elementTag);
    return array;
}

/* ============================
   Values on the stack
   ============================ */

/*
 * @INFO: The compiler has worked out that these never leave their function. They
 * look like any other value, with a count that says that nobody frees them. The
 * code that makes them is in `LlvmIRComposer.generateStackBlock`, which has to
 * agree with these offsets.
 */
_Static_assert(sizeof(AntroBlock) == (ANTRO_ACTORS ? 40 : 16), "the header of a block");
_Static_assert(offsetof(AntroBlock, count) == sizeof(AntroBlock) - 8, "the count");
_Static_assert(offsetof(AntroBlock, size) == sizeof(AntroBlock) - 16, "the size");
_Static_assert(offsetof(AntroBlock, elementTag) == sizeof(AntroBlock) - 2, "the tag of the elements");
_Static_assert(sizeof(AntroArr) == 40 && offsetof(AntroArr, data) == 32 && offsetof(AntroArr, elementSize) == 24, "an array");

/* The function ends, so let go of what a value on its stack holds. */
void antro_stack_drop(void *value) {
    if (value == NULL) return;
    AntroBlock *block = ANTRO_BLOCK(value);
    if (block->kind == ANTRO_KIND_ARR) {
        AntroArr *array = value;
        antro_visit(ANTRO_BLOCK(array->data), array->data, 0, array->length * array->elementSize, drop_reference, NULL);
    } else {
        antro_visit(block, value, 0, block->size, drop_reference, NULL);
    }
}

/* Give an array more room. The old elements stay as they are when an actor may have to go back to them. */
static void grow(AntroArr *array) {
    int64_t capacity = array->capacity < 4 ? 8 : array->capacity * 2;
    char *old = array->data;
    char *data = new_elements(capacity, array->elementSize, array->elementTag);
    int64_t length = array->length * array->elementSize;
    memcpy(data, old, (size_t) length);
    array->data = data;
    array->capacity = capacity;

#if ANTRO_ACTORS
    if (antro_doom(ANTRO_BLOCK(old))) {
        ANTRO_BLOCK(old)->count = 0;
        antro_visit(ANTRO_BLOCK(data), data, 0, length, add_reference, NULL);
        return;
    }
#endif
    antro_free_block(ANTRO_BLOCK(old)); /* @HINT: the references moved, so do not count them */
}

void *antro_arr_at(AntroArr *array, int64_t position, const char *where) {
    if (position < 0 || position >= array->length) {
        antro_panic(error_text(str_format(
            "position %" PRId64 " is outside an array of %" PRId64 " (%s)", position, array->length, where
        )));
        return NULL;
    }
    return array->data + position * array->elementSize;
}

/* The same for an element that is about to change. */
void *antro_arr_write(AntroArr *array, int64_t position, const char *where) {
    char *address = antro_arr_at(array, position, where);
    if (address != NULL) ANTRO_TOUCH(array->data, position * array->elementSize, array->elementSize);
    return address;
}

/* Add an element, which then belongs to the array. */
void antro_arr_push(AntroArr *array, const void *element) {
    if (array->maximum >= 0 && array->length >= array->maximum) {
        antro_panic(error_text(str_format("the array is full; it can hold %" PRId64, array->maximum)));
        if (array->elementTag == -1 || array->elementTag >= ANTRO_TAG_STR) drop_reference((void *) element, array->elementTag == -1, NULL);
        return;
    }
    ANTRO_TOUCH(array, 0, sizeof(AntroArr));
    if (array->length == array->capacity) grow(array);
    ANTRO_TOUCH(array->data, array->length * array->elementSize, array->elementSize);
    memcpy(array->data + array->length * array->elementSize, element, (size_t) array->elementSize);
    array->length++;
}

/* Take the last element out and put it in `out`, where it belongs to the caller. */
void antro_arr_pop(AntroArr *array, void *out) {
    if (array->length == 0) {
        antro_panic_text("cannot pop from an empty array");
        return;
    }
    ANTRO_TOUCH(array, 0, sizeof(AntroArr));
    array->length--;
    char *place = array->data + array->length * array->elementSize;
    ANTRO_TOUCH(array->data, array->length * array->elementSize, array->elementSize);
    memcpy(out, place, (size_t) array->elementSize);
    memset(place, 0, (size_t) array->elementSize);
}

int32_t antro_arr_length(const AntroArr *array) {
    return (int32_t) array->length;
}

AntroArr *antro_arr_slice(const AntroArr *array, int32_t start, int32_t end) {
    if (start < 0 || end < start || end > array->length) {
        antro_panic(error_text(str_format(
            "slice %d to %d is outside an array of %" PRId64, start, end, array->length
        )));
        return NULL;
    }
    AntroArr *slice = antro_arr_new(array->elementSize, array->elementTag, array->maximum, end - start);
    int64_t length = (int64_t) (end - start) * array->elementSize;
    if (length > 0) memcpy(slice->data, array->data + (int64_t) start * array->elementSize, (size_t) length);
    antro_visit(ANTRO_BLOCK(slice->data), slice->data, 0, length, add_reference, NULL);
    return slice;
}

/* @HINT: `.any` elements carry their own tag; everything else gets the tag of the array */
#define ELEMENT_IS_ANY (-1)

static AntroAny box_element(const AntroArr *array, const char *element) {
    AntroAny value = { array->elementTag, 0 };
    switch (array->elementTag) {
        case ELEMENT_IS_ANY: memcpy(&value, element, sizeof value); break;
        case ANTRO_TAG_BOOL: case ANTRO_TAG_UINT8: value.bits = *(const uint8_t *) element; break;
        case ANTRO_TAG_CHAR: value.bits = *(const int8_t *) element; break;
        case ANTRO_TAG_UINT16: value.bits = *(const uint16_t *) element; break;
        case ANTRO_TAG_UINT32: value.bits = *(const uint32_t *) element; break;
        case ANTRO_TAG_INT: value.bits = *(const int32_t *) element; break;
        case ANTRO_TAG_FLOAT: any_set_double(&value, *(const float *) element); value.tag = ANTRO_TAG_FLOAT; break;
        case ANTRO_TAG_LONG: case ANTRO_TAG_UINT64: case ANTRO_TAG_DOUBLE: memcpy(&value.bits, element, 8); break;
        default: value.bits = (int64_t) (intptr_t) *(void *const *) element; break;
    }
    return value;
}

static AntroAny arr_box(const AntroArr *array, int64_t position) {
    return box_element(array, array->data + position * array->elementSize);
}

int32_t antro_arr_contains(const AntroArr *array, const AntroAny *wanted) {
    for (int64_t position = 0; position < array->length; position++) {
        AntroAny value = arr_box(array, position);
        if (antro_any_equal(&value, wanted, 0)) return 1;
    }
    return 0;
}

void antro_arr_reverse(AntroArr *array) {
    int32_t size = array->elementSize;
    char spare[sizeof(AntroAny)];
    ANTRO_TOUCH(array->data, 0, array->length * size);
    for (int64_t low = 0, high = array->length - 1; low < high; low++, high--) {
        memcpy(spare, array->data + low * size, (size_t) size);
        memcpy(array->data + low * size, array->data + high * size, (size_t) size);
        memcpy(array->data + high * size, spare, (size_t) size);
    }
}

/* Sort from low to high with a merge sort, which keeps equal elements in order. */
void antro_arr_sort(AntroArr *array) {
    int64_t size = array->elementSize, length = array->length;
    if (length < 2) return;
    ANTRO_TOUCH(array->data, 0, length * size);

    char *spare = malloc((size_t) (length * size));
    if (spare == NULL) antro_out_of_memory();
    char *from = array->data, *to = spare;

    for (int64_t width = 1; width < length; width *= 2) {
        for (int64_t start = 0; start < length; start += 2 * width) {
            int64_t left = start, middle = start + width < length ? start + width : length;
            int64_t right = middle, end = middle + width < length ? middle + width : length;

            for (int64_t out = start; out < end; out++) {
                int takeRight = left >= middle;
                if (!takeRight && right < end) {
                    AntroAny a = box_element(array, from + left * size), b = box_element(array, from + right * size);
                    takeRight = antro_any_compare(&b, &a, 0);
                }
                memcpy(to + out * size, from + (takeRight ? right++ : left++) * size, (size_t) size);
            }
        }
        char *swap = from;
        from = to;
        to = swap;
    }

    if (from != array->data) memcpy(array->data, from, (size_t) (length * size));
    free(spare);
}

static AntroStr *join(const AntroArr *array, const AntroStr *separator, const char *open, const char *close) {
    AntroStr **parts = malloc((size_t) (array->length + 1) * sizeof(AntroStr *));
    if (parts == NULL) antro_out_of_memory();

    int64_t length = (int64_t) (strlen(open) + strlen(close));
    for (int64_t position = 0; position < array->length; position++) {
        AntroAny value = arr_box(array, position);
        parts[position] = antro_to_str(&value);
        length += parts[position]->length + (position > 0 ? separator->length : 0);
    }

    AntroStr *text = str_alloc(length);
    char *end = text->data;
    memcpy(end, open, strlen(open));
    end += strlen(open);
    for (int64_t position = 0; position < array->length; position++) {
        if (position > 0) {
            memcpy(end, separator->data, (size_t) separator->length);
            end += separator->length;
        }
        memcpy(end, parts[position]->data, (size_t) parts[position]->length);
        end += parts[position]->length;
        antro_release(parts[position]);
    }
    memcpy(end, close, strlen(close));
    free(parts);
    return text;
}

AntroStr *antro_arr_join(const AntroArr *array, const AntroStr *separator) {
    return join(array, separator, "", "");
}

static AntroStr *arr_to_str(const AntroArr *array) {
    if (array == NULL) return str_from("null", 4);
    AntroStr *separator = str_from(", ", 2);
    AntroStr *text = join(array, separator, "@{", "}");
    antro_release(separator);
    return text;
}

/* ============================
   sys.module/io
   ============================ */

#if ANTRO_ACTORS
#define LOCK_FILE(stream) flockfile(stream)
#define UNLOCK_FILE(stream) funlockfile(stream)
#else
#define LOCK_FILE(stream) ((void) 0)
#define UNLOCK_FILE(stream) ((void) 0)
#endif

static void write_str(FILE *stream, const AntroStr *text) {
    fwrite(text->data, 1, (size_t) text->length, stream);
}

void antro_print(const AntroAny *value) {
    AntroStr *text = antro_to_str(value);
    LOCK_FILE(stdout); /* @HINT: keep the lines of different cores apart */
    write_str(stdout, text);
    fputc('\n', stdout);
    UNLOCK_FILE(stdout);
    antro_release(text);
}

void antro_print_inline(const AntroAny *value) {
    AntroStr *text = antro_to_str(value);
    write_str(stdout, text);
    fflush(stdout);
    antro_release(text);
}

void antro_print_error(const AntroAny *value) {
    fflush(stdout);
    AntroStr *text = antro_to_str(value);
    LOCK_FILE(stderr);
    write_str(stderr, text);
    fputc('\n', stderr);
    UNLOCK_FILE(stderr);
    antro_release(text);
}

static AntroStr *read_stream(FILE *stream, int stopAtLineEnd) {
    size_t length = 0, capacity = 256;
    char *data = malloc(capacity);
    if (data == NULL) antro_out_of_memory();

    int letter;
    while ((letter = fgetc(stream)) != EOF && !(stopAtLineEnd && letter == '\n')) {
        if (length == capacity) {
            capacity *= 2;
            char *larger = realloc(data, capacity);
            if (larger == NULL) antro_out_of_memory();
            data = larger;
        }
        data[length++] = (char) letter;
    }

    AntroStr *text = NULL;
    if (!(stopAtLineEnd && letter == EOF && length == 0)) {
        if (stopAtLineEnd && length > 0 && data[length - 1] == '\r') length--;
        text = str_from(data, (int64_t) length);
    }
    free(data);
    return text;
}

static AntroStr *read_line(AntroErr **error) {
    AntroStr *line = read_stream(stdin, 1);
    if (line == NULL) *error = error_text(str_from("there is no more input to read", 30));
    return line;
}

static FILE *open_file(const AntroStr *path, const char *mode, const char *action, AntroErr **error) {
    FILE *file = fopen(path->data, mode);
    if (file == NULL) *error = error_text(str_format("cannot %s '%s': %s", action, path->data, strerror(errno)));
    return file;
}

static AntroStr *read_file(const AntroStr *path, AntroErr **error) {
    FILE *file = open_file(path, "rb", "read", error);
    if (file == NULL) return NULL;
    AntroStr *text = read_stream(file, 0);
    /* @HINT: Opening a folder can succeed; reading it is what fails */
    if (ferror(file)) {
        *error = error_text(str_format("cannot read '%s': %s", path->data, strerror(errno)));
        antro_release(text);
        text = NULL;
    }
    fclose(file);
    return text;
}

static void write_file(const AntroStr *path, const AntroStr *text, const char *mode, AntroErr **error) {
    FILE *file = open_file(path, mode, "write", error);
    if (file == NULL) return;
    write_str(file, text);
    int failed = ferror(file);
    if (fclose(file) != 0 || failed) {
        *error = error_text(str_format("cannot write '%s': %s", path->data, strerror(errno)));
    }
}

/*
 * @INFO: Reading and writing can take long. In a program with actors a thread 
 * outside the cores does it, so that the other fibres can go on.
 */
typedef struct FileJob {
    const AntroStr *path;
    const AntroStr *text;
    const char *mode; /* @HINT: NULL for the next line of the input */
    AntroStr *result;
    AntroErr *error;
} FileJob;

static void do_file_job(void *data) {
    FileJob *job = data;
    if (job->mode == NULL) {
        job->result = read_line(&job->error);
    } else if (job->text == NULL) {
        job->result = read_file(job->path, &job->error);
    } else {
        write_file(job->path, job->text, job->mode, &job->error);
    }
}

static AntroStr *run_file_job(FileJob job, AntroErr **error) {
#if ANTRO_ACTORS
    if (!antro_offload(do_file_job, &job))
#endif
    do_file_job(&job);
    if (job.error != NULL) *error = job.error;
    return job.result;
}

AntroStr *antro_read_line(AntroErr **error) {
    fflush(stdout);
    return run_file_job((FileJob) { NULL, NULL, NULL, NULL, NULL }, error);
}

AntroStr *antro_read_file(const AntroStr *path, AntroErr **error) {
    return run_file_job((FileJob) { path, NULL, "rb", NULL, NULL }, error);
}

void antro_write_file(const AntroStr *path, const AntroStr *text, AntroErr **error) {
    run_file_job((FileJob) { path, text, "wb", NULL, NULL }, error);
}

void antro_append_file(const AntroStr *path, const AntroStr *text, AntroErr **error) {
    run_file_job((FileJob) { path, text, "ab", NULL, NULL }, error);
}

int32_t antro_file_exists(const AntroStr *path) {
    FILE *file = fopen(path->data, "rb");
    if (file == NULL) return 0;
    fclose(file);
    return 1;
}

void antro_delete_file(const AntroStr *path, AntroErr **error) {
    if (remove(path->data) != 0) {
        *error = error_text(str_format("cannot delete '%s': %s", path->data, strerror(errno)));
    }
}

/* ============================
   asserts.module
   ============================ */

AntroStr *antro_get_type(const AntroAny *value) {
    if ((value->tag == ANTRO_TAG_STRUCT || value->tag == ANTRO_TAG_ENUM) && value->bits != 0) {
        const AntroStr *name = ((const AntroObject *) (intptr_t) value->bits)->type->name;
        return str_from(name->data, name->length);
    }
    const char *name = value->bits == 0 && value->tag >= ANTRO_TAG_STR ? "nil" : tag_name(value->tag);
    return str_from(name, (int64_t) strlen(name));
}

void antro_is_type(const AntroAny *value, const AntroStr *wanted, AntroErr **error) {
    /* @HINT: Accept `.int`, `int` and the everyday names */
    const char *name = wanted->data[0] == '.' ? wanted->data + 1 : wanted->data;
    AntroStr *actual = antro_get_type(value);

    int matches = strcmp(name, actual->data) == 0
        || strcmp(name, "any") == 0
        || ((strcmp(name, "number") == 0 || strcmp(name, "anynumber") == 0) && is_number(value->tag))
        || (strcmp(name, "boolean") == 0 && value->tag == ANTRO_TAG_BOOL)
        || (strcmp(name, "string") == 0 && value->tag == ANTRO_TAG_STR)
        || (strcmp(name, "array") == 0 && value->tag == ANTRO_TAG_ARR)
        || (strcmp(name, "null") == 0 && strcmp(actual->data, "nil") == 0);
    if (!matches) *error = error_text(str_format("expected %s but found %s", name, actual->data));
    antro_release(actual);
}

void antro_assert_true(int32_t condition, const AntroStr *message, AntroErr **error) {
    if (!condition) *error = antro_error_new(message);
}

void antro_assert_equal(const AntroAny *actual, const AntroAny *expected, AntroErr **error) {
    if (!antro_any_equal(actual, expected, 0)) {
        AntroStr *wanted = antro_to_str(expected), *found = antro_to_str(actual);
        *error = error_text(str_format("expected %s but found %s", wanted->data, found->data));
        antro_release(wanted);
        antro_release(found);
    }
}

/* ============================
   sys.module/str
   ============================ */

int32_t antro_str_length(const AntroStr *text) {
    return (int32_t) text->length;
}

AntroStr *antro_str_slice(const AntroStr *text, int32_t start, int32_t end) {
    if (start < 0 || end < start || end > text->length) {
        antro_panic(error_text(str_format("slice %d to %d is outside a string of %" PRId64, start, end, text->length)));
        return NULL;
    }
    return str_from(text->data + start, end - start);
}

int32_t antro_str_char_at(const AntroStr *text, int32_t position) {
    if (position < 0 || position >= text->length) {
        antro_panic(error_text(str_format("position %d is outside a string of %" PRId64, position, text->length)));
        return 0;
    }
    return (signed char) text->data[position];
}

static int64_t find_from(const AntroStr *text, const AntroStr *part, int64_t start) {
    for (int64_t position = start; position + part->length <= text->length; position++) {
        if (memcmp(text->data + position, part->data, (size_t) part->length) == 0) return position;
    }
    return -1;
}

int32_t antro_str_find(const AntroStr *text, const AntroStr *part) {
    return (int32_t) find_from(text, part, 0);
}

int32_t antro_str_contains(const AntroStr *text, const AntroStr *part) {
    return find_from(text, part, 0) >= 0;
}

int32_t antro_str_starts_with(const AntroStr *text, const AntroStr *part) {
    return part->length <= text->length && memcmp(text->data, part->data, (size_t) part->length) == 0;
}

int32_t antro_str_ends_with(const AntroStr *text, const AntroStr *part) {
    return part->length <= text->length
        && memcmp(text->data + text->length - part->length, part->data, (size_t) part->length) == 0;
}

AntroArr *antro_str_split(const AntroStr *text, const AntroStr *separator) {
    AntroArr *parts = antro_arr_new(sizeof(AntroStr *), ANTRO_TAG_STR, -1, 0);
    AntroStr *part;

    if (separator->length == 0) {
        for (int64_t position = 0; position < text->length; position++) {
            part = str_from(text->data + position, 1);
            antro_arr_push(parts, &part);
        }
        return parts;
    }

    int64_t start = 0, found;
    while ((found = find_from(text, separator, start)) >= 0) {
        part = str_from(text->data + start, found - start);
        antro_arr_push(parts, &part);
        start = found + separator->length;
    }
    part = str_from(text->data + start, text->length - start);
    antro_arr_push(parts, &part);
    return parts;
}

AntroStr *antro_str_replace(const AntroStr *text, const AntroStr *part, const AntroStr *replacement) {
    if (part->length == 0) {
        antro_retain(text);
        return (AntroStr *) text;
    }
    AntroArr *parts = antro_str_split(text, part);
    AntroStr *result = antro_arr_join(parts, replacement);
    antro_release(parts);
    return result;
}

static int is_space(char letter) {
    return letter == ' ' || (letter >= '\t' && letter <= '\r');
}

AntroStr *antro_str_trim(const AntroStr *text) {
    int64_t start = 0, end = text->length;
    while (start < end && is_space(text->data[start])) start++;
    while (end > start && is_space(text->data[end - 1])) end--;
    return str_from(text->data + start, end - start);
}

/* @NOTE: Only the letters a to z change case; other scripts need Unicode tables. */
static AntroStr *change_case(const AntroStr *source, char first, char last, int offset) {
    AntroStr *text = str_from(source->data, source->length);
    for (int64_t position = 0; position < text->length; position++) {
        if (text->data[position] >= first && text->data[position] <= last) text->data[position] += (char) offset;
    }
    return text;
}

AntroStr *antro_str_upper(const AntroStr *text) {
    return change_case(text, 'a', 'z', 'A' - 'a');
}

AntroStr *antro_str_lower(const AntroStr *text) {
    return change_case(text, 'A', 'Z', 'a' - 'A');
}

AntroStr *antro_str_repeat(const AntroStr *text, int32_t count) {
    if (count < 0) count = 0;
    AntroStr *repeated = str_alloc(text->length * count);
    for (int32_t turn = 0; turn < count; turn++) {
        memcpy(repeated->data + text->length * turn, text->data, (size_t) text->length);
    }
    return repeated;
}

static int64_t parse_integer(const AntroStr *text, int64_t minimum, int64_t maximum, AntroErr **error) {
    char *end;
    errno = 0;
    long long number = strtoll(text->data, &end, 10);
    if (text->length == 0 || is_space(text->data[0]) || end != text->data + text->length) {
        *error = error_text(str_format("'%s' is not a whole number", text->data));
        return 0;
    }
    if (errno == ERANGE || number < minimum || number > maximum) {
        *error = error_text(str_format("'%s' is too large or too small", text->data));
        return 0;
    }
    return number;
}

int32_t antro_parse_int(const AntroStr *text, AntroErr **error) {
    return (int32_t) parse_integer(text, INT32_MIN, INT32_MAX, error);
}

int64_t antro_parse_long(const AntroStr *text, AntroErr **error) {
    return parse_integer(text, INT64_MIN, INT64_MAX, error);
}

double antro_parse_double(const AntroStr *text, AntroErr **error) {
    char *end;
    double number = strtod(text->data, &end);
    if (text->length == 0 || is_space(text->data[0]) || end != text->data + text->length) {
        *error = error_text(str_format("'%s' is not a number", text->data));
        return 0;
    }
    return number;
}

/* ============================
   sys.module/math
   ============================ */

double antro_min(double left, double right) { return left < right ? left : right; }
double antro_max(double left, double right) { return left > right ? left : right; }
int64_t antro_min_int(int64_t left, int64_t right) { return left < right ? left : right; }
int64_t antro_max_int(int64_t left, int64_t right) { return left > right ? left : right; }
int64_t antro_abs_int(int64_t number) { return number < 0 ? (int64_t) (0 - (uint64_t) number) : number; }

static uint64_t next_random(void) {
    if (randomState == 0) {
        randomState = ((uint64_t) time(NULL) << 20) ^ (uint64_t) antro_monotonic() ^ (uint64_t) (uintptr_t) &randomState
            ^ UINT64_C(0x9E3779B97F4A7C15);
        if (randomState == 0) randomState = 1;
    }
    randomState ^= randomState >> 12;
    randomState ^= randomState << 25;
    randomState ^= randomState >> 27;
    return randomState * UINT64_C(0x2545F4914F6CDD1D);
}

/* From 0 up to, and not including, 1. */
double antro_random(void) {
    return (double) (next_random() >> 11) / 9007199254740992.0;
}

/* From `low` up to, and not including, `high`. */
int32_t antro_random_int(int32_t low, int32_t high) {
    if (high <= low) {
        antro_panic(error_text(str_format("there is no number from %d up to %d", low, high)));
        return low;
    }
    uint64_t span = (uint64_t) ((int64_t) high - low);
    return (int32_t) (low + (int64_t) (next_random() % span));
}

int32_t antro_to_int(double number, AntroErr **error) {
    if (!(number > -2147483649.0 && number < 2147483648.0)) {
        AntroStr *text = double_to_str(number);
        *error = error_text(str_format("%s does not fit in .int", text->data));
        antro_release(text);
        return 0;
    }
    return (int32_t) number;
}

int64_t antro_to_long(double number, AntroErr **error) {
    if (!(number >= -9223372036854775808.0 && number < 9223372036854775808.0)) {
        AntroStr *text = double_to_str(number);
        *error = error_text(str_format("%s does not fit in .long", text->data));
        antro_release(text);
        return 0;
    }
    return (int64_t) number;
}

double antro_to_double(int64_t number) { return (double) number; }

/* ============================
   sys.module/time
   ============================ */

#ifdef _WIN32

int64_t antro_now(void) {
    FILETIME file;
    GetSystemTimeAsFileTime(&file);
    uint64_t ticks = ((uint64_t) file.dwHighDateTime << 32) | file.dwLowDateTime;
    return (int64_t) (ticks / 10000 - UINT64_C(11644473600000));
}

int64_t antro_monotonic(void) {
    LARGE_INTEGER count, frequency;
    QueryPerformanceCounter(&count);
    QueryPerformanceFrequency(&frequency);
    return (int64_t) ((double) count.QuadPart * 1e9 / (double) frequency.QuadPart);
}

void antro_sleep(int64_t milliseconds) {
    fflush(stdout);
    if (milliseconds > 0) Sleep((DWORD) milliseconds);
}

#else

/* Milliseconds since 1 January 1970. */
int64_t antro_now(void) {
    struct timespec moment;
    clock_gettime(CLOCK_REALTIME, &moment);
    return (int64_t) moment.tv_sec * 1000 + moment.tv_nsec / 1000000;
}

/* Nanoseconds on a clock that never goes back; only the difference has a meaning. */
int64_t antro_monotonic(void) {
    struct timespec moment;
    clock_gettime(CLOCK_MONOTONIC, &moment);
    return (int64_t) moment.tv_sec * 1000000000 + moment.tv_nsec;
}

void antro_sleep(int64_t milliseconds) {
    fflush(stdout);
#if ANTRO_ACTORS
    if (antro_fiber_sleep(milliseconds)) return;
#endif
    if (milliseconds <= 0) return;
    struct timespec left = { milliseconds / 1000, (milliseconds % 1000) * 1000000 };
    while (nanosleep(&left, &left) != 0 && errno == EINTR) { }
}

#endif

/* The time in nanoseconds that the current fibre has been running, without the time that it waited. */
#if !ANTRO_ACTORS
int64_t antro_fiber_cpu_time(void) {
    return (int64_t) ((double) clock() * 1e9 / CLOCKS_PER_SEC);
}
#endif

/* ============================
   sys.module/os
   ============================ */

/* The arguments after the name of the program. */
AntroArr *antro_args(void) {
    AntroArr *arguments = antro_arr_new(sizeof(AntroStr *), ANTRO_TAG_STR, -1, 0);
    for (int32_t position = 1; position < argumentCount; position++) {
        AntroStr *argument = str_from(argumentValues[position], (int64_t) strlen(argumentValues[position]));
        antro_arr_push(arguments, &argument);
    }
    return arguments;
}

AntroStr *antro_get_env(const AntroStr *name, AntroErr **error) {
    const char *value = getenv(name->data);
    if (value == NULL) {
        *error = error_text(str_format("the environment variable '%s' is not set", name->data));
        return NULL;
    }
    return str_from(value, (int64_t) strlen(value));
}

void antro_exit(int32_t code) {
    antro_stop();
#if ANTRO_ACTORS
    _Exit(code); /* @HINT: other cores are still running, so do not run any cleaning up */
#endif
    exit(code);
}
