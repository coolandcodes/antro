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
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef _WIN32
#include <windows.h>
#endif

/* ============================
   Memory
   ============================ */

/*
 * @NOTE: Memory is handed out from chunks that are only freed when the program 
 * ends. 
 *
 * @TODO: Replace with reference counting once the compiler inserts the counts.
 */
typedef struct Chunk {
    struct Chunk *next;
    size_t used;
    size_t size;
} Chunk;

#define CHUNK_HEADER ((sizeof(Chunk) + 15) & ~(size_t) 15)
#define CHUNK_SIZE ((size_t) 64 * 1024)

static ANTRO_LOCAL Chunk *chunks = NULL;

void antro_out_of_memory(void) {
    fputs("fatal: out of memory\n", stderr);
    exit(3);
}

void *antro_alloc(int64_t requested) {
    if (requested < 0 || (uint64_t) requested > SIZE_MAX / 4) antro_out_of_memory();
    size_t size = ((size_t) requested + 15) & ~(size_t) 15;

    if (chunks == NULL || chunks->size - chunks->used < size) {
        size_t capacity = size > CHUNK_SIZE / 4 ? size : CHUNK_SIZE;
        Chunk *chunk = calloc(1, CHUNK_HEADER + capacity);
        if (chunk == NULL) antro_out_of_memory();
        chunk->size = capacity;

        /* @HINT: Keep the current chunk in front when a large block gets a chunk of its own */
        if (chunks != NULL && capacity == size) {
            chunk->used = size;
            chunk->next = chunks->next;
            chunks->next = chunk;
            return (char *) chunk + CHUNK_HEADER;
        }
        chunk->next = chunks;
        chunks = chunk;
    }

    void *memory = (char *) chunks + CHUNK_HEADER + chunks->used;
    chunks->used += size;
    return memory;
}

/* Memory for a value that can change: everything but strings. */
void *antro_alloc_block(int64_t size) {
#if ANTRO_ACTORS
    if (size < 0) antro_out_of_memory();
    AntroBlock *block = antro_alloc(size + (int64_t) sizeof(AntroBlock));
    block->size = size;
    block->stamp = antro_message;
    return block + 1;
#else
    return antro_alloc(size);
#endif
}

static AntroStr *str_alloc(int64_t length) {
    AntroStr *text = antro_alloc((int64_t) sizeof(AntroStr) + length + 1);
    text->length = length;
    return text;
}

static AntroStr *str_from(const char *data, int64_t length) {
    AntroStr *text = str_alloc(length);
    if (length > 0) memcpy(text->data, data, (size_t) length);
    return text;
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

void antro_stop(void) {
    fflush(stdout);
#if !ANTRO_ACTORS
    while (chunks != NULL) {
        Chunk *next = chunks->next;
        free(chunks);
        chunks = next;
    }
#endif
}

#if !ANTRO_ACTORS

/* Run a program: give the global constants their value, and then run `begin`. */
int32_t antro_run(void (*setUp)(void), int32_t (*begin)(void)) {
    setUp();
    AntroErr *panic = antro_take_panic();
    int32_t code = panic != NULL ? antro_report(panic, NULL) : begin();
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

AntroErr *antro_error_new(const AntroStr *message) {
    AntroErr *error = antro_alloc_block(sizeof(AntroErr));
    error->message = (AntroStr *) message;
    return error;
}

static AntroErr *error_text(AntroStr *message) {
    return antro_error_new(message);
}

/* Mark an error as ejected and link the error that led to it. */
void antro_eject(AntroErr *error, AntroErr *cause, AntroStr *note) {
    ANTRO_TOUCH(error, 0, sizeof(AntroErr));
    error->ejected = 1;
    if (note != NULL) error->note = note;

    /* @HINT: Ejecting an error that is already part of the chain must not turn the chain into a loop */
    for (AntroErr *link = cause; link != NULL; link = link->cause) {
        if (link == error) return;
    }
    if (cause != NULL) error->cause = cause;
}

void antro_panic(AntroErr *error) {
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
    return error->message;
}

int32_t antro_err_is_ejected(const AntroErr *error) {
    return error->ejected;
}

/* The message of the error that led to this one; the text is empty when there is none. */
AntroStr *antro_err_cause(const AntroErr *error) {
    return error->cause != NULL ? error->cause->message : str_from("", 0);
}

AntroArr *antro_err_unwrap(AntroErr *error) {
    int64_t length = 0;
    for (AntroErr *link = error; link != NULL; link = link->cause) length++;

    AntroArr *chain = antro_arr_new(sizeof(AntroErr *), ANTRO_TAG_ERR, -1, length);
    int64_t position = 0;
    for (AntroErr *link = error; link != NULL; link = link->cause) {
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
        case ANTRO_TAG_STR: return value->bits == 0 ? str_from("null", 4) : (AntroStr *) (intptr_t) value->bits;
        case ANTRO_TAG_ARR: return arr_to_str((const AntroArr *) (intptr_t) value->bits);
        case ANTRO_TAG_STRUCT: {
            const AntroObject *object = (const AntroObject *) (intptr_t) value->bits;
            return object == NULL ? str_from("null", 4) : str_format("%s[...]", object->type->name->data);
        }
        case ANTRO_TAG_ENUM: {
            const AntroEnum *item = (const AntroEnum *) (intptr_t) value->bits;
            return item == NULL ? str_from("null", 4) : str_format("%s:%s", item->type->name->data, item->itemName->data);
        }
        case ANTRO_TAG_ERR: return value->bits == 0 ? str_from("null", 4) : ((const AntroErr *) (intptr_t) value->bits)->message;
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
        out->bits = (int64_t) (intptr_t) antro_str_concat(antro_to_str(left), antro_to_str(right));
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
        antro_panic(error_text(str_format("%s does not fit in .%s", antro_to_str(value)->data, tag_name(tag))));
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

AntroArr *antro_arr_new(int32_t elementSize, int32_t elementTag, int64_t maximum, int64_t length) {
    AntroArr *array = antro_alloc_block(sizeof(AntroArr));
    array->elementSize = elementSize;
    array->elementTag = elementTag;
    array->maximum = maximum;
    array->length = length;
    array->capacity = length;
    array->data = antro_alloc_block(length * elementSize);
    return array;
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

void antro_arr_push(AntroArr *array, const void *element) {
    if (array->maximum >= 0 && array->length >= array->maximum) {
        antro_panic(error_text(str_format("the array is full; it can hold %" PRId64, array->maximum)));
        return;
    }
    ANTRO_TOUCH(array, 0, sizeof(AntroArr));
    if (array->length == array->capacity) {
        int64_t capacity = array->capacity < 4 ? 8 : array->capacity * 2;
        char *data = antro_alloc_block(capacity * array->elementSize);
        if (array->length > 0) memcpy(data, array->data, (size_t) (array->length * array->elementSize));
        array->data = data;
        array->capacity = capacity;
    }
    ANTRO_TOUCH(array->data, array->length * array->elementSize, array->elementSize);
    memcpy(array->data + array->length * array->elementSize, element, (size_t) array->elementSize);
    array->length++;
}

void *antro_arr_pop(AntroArr *array) {
    if (array->length == 0) {
        antro_panic_text("cannot pop from an empty array");
        return NULL;
    }
    ANTRO_TOUCH(array, 0, sizeof(AntroArr));
    array->length--;
    return array->data + array->length * array->elementSize;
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
    if (end > start) memcpy(slice->data, array->data + (int64_t) start * array->elementSize, (size_t) ((int64_t) (end - start) * array->elementSize));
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
    return join(array, str_from(", ", 2), "@{", "}");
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
    const AntroStr *text = antro_to_str(value);
    LOCK_FILE(stdout); /* @HINT: keep the lines of different cores apart */
    write_str(stdout, text);
    fputc('\n', stdout);
    UNLOCK_FILE(stdout);
}

void antro_print_inline(const AntroAny *value) {
    write_str(stdout, antro_to_str(value));
    fflush(stdout);
}

void antro_print_error(const AntroAny *value) {
    fflush(stdout);
    const AntroStr *text = antro_to_str(value);
    LOCK_FILE(stderr);
    write_str(stderr, text);
    fputc('\n', stderr);
    UNLOCK_FILE(stderr);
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
    if (ferror(file)) *error = error_text(str_format("cannot read '%s': %s", path->data, strerror(errno)));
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
}

void antro_assert_true(int32_t condition, const AntroStr *message, AntroErr **error) {
    if (!condition) *error = antro_error_new(message);
}

void antro_assert_equal(const AntroAny *actual, const AntroAny *expected, AntroErr **error) {
    if (!antro_any_equal(actual, expected, 0)) {
        *error = error_text(str_format("expected %s but found %s", antro_to_str(expected)->data, antro_to_str(actual)->data));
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
        return str_from("", 0);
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
    if (part->length == 0) return (AntroStr *) text;
    return antro_arr_join(antro_str_split(text, part), replacement);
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
        *error = error_text(str_format("%s does not fit in .int", double_to_str(number)->data));
        return 0;
    }
    return (int32_t) number;
}

int64_t antro_to_long(double number, AntroErr **error) {
    if (!(number >= -9223372036854775808.0 && number < 9223372036854775808.0)) {
        *error = error_text(str_format("%s does not fit in .long", double_to_str(number)->data));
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
