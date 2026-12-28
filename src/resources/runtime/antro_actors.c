/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/*
 * @INFO: Actors, fibres and the scheduler. Only linked into programs that use them.
 *
 *   - Every core has one thread with an event loop. It runs one fibre at a time.
 *   - An actor belongs to one core and works on one message at a time. While it 
 *     works it has a fibre, with a stack of its own; an idle actor has none.
 *   - Cores share nothing but queues: one for every ordered pair, with a single
 *     producer and a single consumer.
 *   - A fibre lets others run when its budget is used up, except between 
 *     `synchronize_on` and `release_on`.
 *   - A core without work asks another one for an actor. Actors only move 
 *     between two messages, together with their mailbox and state cache.
 *   - The actor that starts another one is its parent. An actor that panics too
 *     often stops, with everything below it, and its parent is told.
 *   - The compiler counts references without any locks, because no two cores ever
 *     use the same value: everything is copied on its way to another actor.
 *   - Calls that block run on a few threads outside the cores.
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "antro_runtime.h"

#include <errno.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#ifndef MAP_ANONYMOUS
#define MAP_ANONYMOUS MAP_ANON
#endif

#if defined(__has_feature)
#if __has_feature(thread_sanitizer)
#define ANTRO_TSAN 1
#include <sanitizer/tsan_interface.h>
#endif
#if __has_feature(address_sanitizer)
#define ANTRO_ASAN 1
#include <sanitizer/common_interface_defs.h>
#endif
#endif

#define MAX_CORES 64
#define POOL_THREADS 4
#define SOURCES (MAX_CORES + POOL_THREADS)
#define QUEUE_SIZE 256                      /* @HINT: a power of two */
#define FIBER_STACK ((size_t) 1024 * 1024)  /* @HINT: only the pages that are used take memory */
#define MAIN_STACK ((size_t) 64 * 1024 * 1024)
#define BUDGET 4000
#define SECTION 4096
#define MINIMUM_STAY 1000000                /* nanoseconds before an actor can move again */
#define MAX_RESTARTS 3                      /* @HINT: the trait `RestartLimit` changes these two for one actor */
#define RESTART_SECONDS 5
#define LARGEST_LIMIT 1000
#define SMALL_PAYLOAD 112
#define SPIN_TIME 30000                     /* nanoseconds that an idle core keeps looking before it sleeps */
#define SHORT_SPIN_TIME 2000                /* the same when there are more threads than processors */

typedef struct Core Core;
typedef struct Actor Actor;
typedef struct Fiber Fiber;
typedef AntroErr *(*Handler)(void *object, void *payload);

typedef enum Kind { CALL, REPLY, RESUME, STEAL, NOTHING_TO_STEAL, MOVE } Kind;

/* What a message is about. The runtime sends the last two by itself. */
typedef enum Role { WORK, CHILD_FAILED, STOP } Role;

typedef struct Message {
    struct Message *next;
    Kind kind;
    Role role;
    int32_t fromCore;
    uint64_t sequence;  /* counts what `fromCore` sent to the target */
    Actor *target;
    Actor *sender;      /* set while the message is on its way between cores */
    Fiber *waiter;      /* the fibre that waits for the reply, or NULL */
    Handler handler;
    AntroParcel parcel; /* the memory of the arguments, and later of the reply */
    AntroErr *error;
    int32_t panicked;
    int32_t isLarge;
} Message; /* @HINT: the arguments and the result follow right after it */

#define MESSAGE_HEADER ((sizeof(Message) + 15) & ~(size_t) 15)

struct Actor {
    void *object;
    const AntroType *type;
    _Atomic(Core *) home;
    Message *first, *last;          /* the mailbox */
    Message *early;                 /* arrived before messages that were sent before them */
    int32_t isReady;                /* in the run queue, or running */
    int32_t isStopped;
    uint64_t stamp;                 /* the number of the current message */
    int64_t arrival;
    int64_t *failures;              /* when the last `maxRestarts` panics were */
    int64_t failureCount;
    int32_t maxRestarts;
    int32_t withinSeconds;
    Handler childFailed;            /* from the trait `Supervisor`, or NULL */
    Actor *parent;                  /* never changes; NULL for one that `begin` started */
    Actor *firstChild;              /* only the home of the parent touches the list */
    Actor *nextSibling;
    Actor *nextReady;
#ifdef ANTRO_CHECK_COUNTS
    Actor *nextMade;
#endif
    _Atomic(Actor *) waitingFor;
    _Atomic(int32_t) inFlight;      /* messages it sent that have not arrived */
    AntroBlock **changed;           /* what the current message changed, for the state cache */
    int32_t *sections;
    int32_t changedCount, changedSpace;
    AntroBlock **doomed;            /* values without references that the old state may still need */
    int32_t doomedCount, doomedSpace;
    uint64_t *sent;                 /* per core; only that core touches its entry */
    uint64_t *received;             /* per core; only the home touches it */
    AntroArena arena;               /* the memory of everything that belongs to the actor */
};

struct Fiber {
    void *stackPointer;
    char *stack;
    size_t stackSize;
    Core *core;
    Actor *actor;                   /* NULL for `begin` */
    Fiber *next;
    int32_t isDone;
    int64_t cpuTime;
    Message wakeUp;                 /* used when another thread has to wake the fibre */
    void (*work)(void *);
    void *workData;
    int64_t deadline;
#ifdef ANTRO_TSAN
    void *tsan;
#endif
};

typedef struct Queue {
    _Alignas(64) _Atomic(uint32_t) head;
    _Alignas(64) _Atomic(uint32_t) tail;
    Message *items[QUEUE_SIZE];
} Queue;

struct Core {
    _Alignas(64) int32_t id;
    pthread_t thread;
    void *schedulerStack;
    Actor *firstActor, *lastActor;  /* actors with messages */
    Fiber *firstFiber, *lastFiber;  /* fibres that can go on */
    int32_t takeFiberNext;
    Fiber *spareFibers;
    Fiber *timers;                  /* sorted; the first one is due first */
    Message *spareMessages;
    int32_t spareCount;
    Message *overflowFirst[MAX_CORES], *overflowLast[MAX_CORES];
    int32_t overflowCount;
    Message stealRequest;
    int32_t isStealing;
    int32_t nextVictim;
    int64_t sliceStart;
#ifdef ANTRO_TSAN
    void *tsan;
#endif
#ifdef ANTRO_ASAN
    const void *asanBottom;
    size_t asanSize;
#endif
    _Alignas(64) _Atomic(int32_t) load;     /* how many actors wait for their turn */
    _Atomic(uint64_t) sent, processed;      /* @HINT: only this core writes them */
    _Atomic(uint64_t) activity;
    _Alignas(64) _Atomic(int32_t) isParked;
    pthread_mutex_t lock;
    pthread_cond_t wake;
};

static Core *cores;
#ifdef ANTRO_CHECK_COUNTS
static _Atomic(Actor *) allActors;
#endif
static int32_t coreCount = 1;
static Queue **queues; /* [from * MAX_CORES + to], made when first used */
static pthread_mutex_t queueLock = PTHREAD_MUTEX_INITIALIZER;
static _Atomic(int32_t) parkedCount;
static _Atomic(int32_t) outsideCount; /* timers and jobs on other threads */
static _Atomic(int32_t) isStopping;
static _Atomic(int32_t) mainIsDone;
static _Atomic(uint32_t) nextHome;
static int32_t (*mainFunction)(void);
static int32_t mainCode;
static int useCache = 1;
static int64_t spinTime = SHORT_SPIN_TIME;

static _Thread_local Core *core;
static _Thread_local Fiber *fiber;   /* the one that runs, or NULL in the scheduler */
static _Thread_local Actor *actor;   /* the one that runs, or NULL */
static AntroArena constantArena;     /* for the global constants, which every core can read */
static AntroArena mainArena;         /* for `begin` */
static _Thread_local int32_t regions;
static _Thread_local int32_t yieldAfterRegion;

/* ============================
   Switching stacks
   ============================ */

/* Save the registers on this stack, note where it ends, and go on with the other one. */
void antro_switch(void **from, void *to);

#ifdef __APPLE__
#define SYMBOL "_antro_switch"
#else
#define SYMBOL "antro_switch"
#endif

#if defined(__x86_64__)
__asm__(
    ".text\n.globl " SYMBOL "\n" SYMBOL ":\n"
    "  pushq %rbp\n  pushq %rbx\n  pushq %r12\n  pushq %r13\n  pushq %r14\n  pushq %r15\n"
    "  subq $8, %rsp\n  stmxcsr (%rsp)\n  fnstcw 4(%rsp)\n"
    "  movq %rsp, (%rdi)\n  movq %rsi, %rsp\n"
    "  ldmxcsr (%rsp)\n  fldcw 4(%rsp)\n  addq $8, %rsp\n"
    "  popq %r15\n  popq %r14\n  popq %r13\n  popq %r12\n  popq %rbx\n  popq %rbp\n"
    "  ret\n"
);

static void *prepare_stack(char *top, void (*start)(void)) {
    uintptr_t *stack = (uintptr_t *) ((uintptr_t) top & ~(uintptr_t) 15);
    *--stack = 0;                    /* @HINT: keeps the stack aligned when `start` begins */
    *--stack = (uintptr_t) start;
    for (int index = 0; index < 6; index++) *--stack = 0;
    --stack;
    uint32_t mxcsr = 0x1F80;
    uint16_t control = 0x037F;
    memcpy(stack, &mxcsr, sizeof mxcsr);
    memcpy((char *) stack + 4, &control, sizeof control);
    return stack;
}
#elif defined(__aarch64__)
__asm__(
    ".text\n.globl " SYMBOL "\n.p2align 2\n" SYMBOL ":\n"
    "  sub sp, sp, #160\n"
    "  stp x19, x20, [sp, #0]\n  stp x21, x22, [sp, #16]\n  stp x23, x24, [sp, #32]\n"
    "  stp x25, x26, [sp, #48]\n  stp x27, x28, [sp, #64]\n  stp x29, x30, [sp, #80]\n"
    "  stp d8, d9, [sp, #96]\n  stp d10, d11, [sp, #112]\n  stp d12, d13, [sp, #128]\n  stp d14, d15, [sp, #144]\n"
    "  mov x9, sp\n  str x9, [x0]\n  mov sp, x1\n"
    "  ldp x19, x20, [sp, #0]\n  ldp x21, x22, [sp, #16]\n  ldp x23, x24, [sp, #32]\n"
    "  ldp x25, x26, [sp, #48]\n  ldp x27, x28, [sp, #64]\n  ldp x29, x30, [sp, #80]\n"
    "  ldp d8, d9, [sp, #96]\n  ldp d10, d11, [sp, #112]\n  ldp d12, d13, [sp, #128]\n  ldp d14, d15, [sp, #144]\n"
    "  add sp, sp, #160\n  ret\n"
);

static void *prepare_stack(char *top, void (*start)(void)) {
    uintptr_t *stack = (uintptr_t *) (((uintptr_t) top & ~(uintptr_t) 15) - 160);
    memset(stack, 0, 160);
    stack[11] = (uintptr_t) start; /* x30 */
    return stack;
}
#else
#error "actors need an x86-64 or arm64 processor"
#endif

static int64_t now(void) {
    return antro_monotonic();
}

static void to_scheduler(void) {
    Fiber *self = fiber;
    self->cpuTime += now() - core->sliceStart;
#ifdef ANTRO_TSAN
    __tsan_switch_to_fiber(core->tsan, 0);
#endif
#ifdef ANTRO_ASAN
    void *fake;
    __sanitizer_start_switch_fiber(&fake, core->asanBottom, core->asanSize);
#endif
    antro_switch(&self->stackPointer, core->schedulerStack);
#ifdef ANTRO_ASAN
    __sanitizer_finish_switch_fiber(fake, &core->asanBottom, &core->asanSize);
#endif
}

static void to_fiber(Fiber *next) {
    fiber = next;
    actor = next->actor;
    antro_message = actor != NULL ? actor->stamp : 0;
    antro_arena = actor != NULL ? &actor->arena : &mainArena;
    antro_budget = BUDGET;
    core->sliceStart = now();
#ifdef ANTRO_TSAN
    __tsan_switch_to_fiber(next->tsan, 0);
#endif
#ifdef ANTRO_ASAN
    void *fake;
    __sanitizer_start_switch_fiber(&fake, next->stack, next->stackSize);
#endif
    antro_switch(&core->schedulerStack, next->stackPointer);
#ifdef ANTRO_ASAN
    __sanitizer_finish_switch_fiber(fake, NULL, NULL);
#endif
    fiber = NULL;
    actor = NULL;
    antro_arena = NULL;
    antro_message = 0;
}

static void fatal(const char *message) {
    fflush(stdout);
    fprintf(stderr, "fatal: %s\n", message);
    _Exit(3);
}

static void run_messages(void);

static void fiber_start(void) {
#ifdef ANTRO_ASAN
    __sanitizer_finish_switch_fiber(NULL, &core->asanBottom, &core->asanSize);
#endif
    for (;;) {
        if (fiber->actor == NULL) {
            mainCode = mainFunction();
            atomic_store(&mainIsDone, 1);
        } else {
            run_messages();
        }
        fiber->isDone = 1;
        to_scheduler();
    }
}

static Fiber *new_fiber(size_t size) {
    size_t page = (size_t) sysconf(_SC_PAGESIZE);
    Fiber *made = calloc(1, sizeof(Fiber));
    char *stack = mmap(NULL, size + page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (made == NULL || stack == MAP_FAILED) fatal("no memory left for another fibre");
    /* @HINT: The lowest page cannot be used, so that a stack that grows too large stops the program at once */
    mprotect(stack, page, PROT_NONE);
    made->stack = stack + page;
    made->stackSize = size;
    made->core = core;
    made->stackPointer = prepare_stack(made->stack + size, fiber_start);
#ifdef ANTRO_TSAN
    made->tsan = __tsan_create_fiber(0);
#endif
    return made;
}

/* ============================
   Queues between cores
   ============================ */

static Queue *queue_between(int32_t from, int32_t to) {
    _Atomic(Queue *) *place = (_Atomic(Queue *) *) &queues[from * MAX_CORES + to];
    Queue *queue = atomic_load_explicit(place, memory_order_acquire);
    if (queue != NULL) return queue;

    pthread_mutex_lock(&queueLock);
    queue = atomic_load(place);
    if (queue == NULL) {
        if (posix_memalign((void **) &queue, 64, sizeof(Queue)) != 0) antro_out_of_memory();
        memset(queue, 0, sizeof(Queue));
        atomic_store_explicit(place, queue, memory_order_release);
    }
    pthread_mutex_unlock(&queueLock);
    return queue;
}

static int queue_push(Queue *queue, Message *message) {
    uint32_t tail = atomic_load_explicit(&queue->tail, memory_order_relaxed);
    if (tail - atomic_load_explicit(&queue->head, memory_order_acquire) == QUEUE_SIZE) return 0;
    queue->items[tail % QUEUE_SIZE] = message;
    atomic_store_explicit(&queue->tail, tail + 1, memory_order_release);
    return 1;
}

static Message *queue_pop(Queue *queue) {
    uint32_t head = atomic_load_explicit(&queue->head, memory_order_relaxed);
    if (head == atomic_load_explicit(&queue->tail, memory_order_acquire)) return NULL;
    Message *message = queue->items[head % QUEUE_SIZE];
    atomic_store_explicit(&queue->head, head + 1, memory_order_release);
    return message;
}

static void wake(Core *other) {
    atomic_thread_fence(memory_order_seq_cst);
    if (!atomic_load_explicit(&other->isParked, memory_order_relaxed)) return;
    pthread_mutex_lock(&other->lock);
    pthread_cond_signal(&other->wake);
    pthread_mutex_unlock(&other->lock);
}

/* Send to another core without waiting. What does not fit in the queue follows later, in the same order. */
static void push_to(Core *other, Message *message) {
    int32_t to = other->id;
    if (core->overflowFirst[to] == NULL && queue_push(queue_between(core->id, to), message)) {
        wake(other);
        return;
    }
    message->next = NULL;
    if (core->overflowFirst[to] == NULL) core->overflowFirst[to] = message; else core->overflowLast[to]->next = message;
    core->overflowLast[to] = message;
    core->overflowCount++;
}

static void flush_overflow(void) {
    for (int32_t to = 0; to < coreCount && core->overflowCount > 0; to++) {
        int pushed = 0;
        while (core->overflowFirst[to] != NULL) {
            Message *message = core->overflowFirst[to];
            Message *next = message->next;
            if (!queue_push(queue_between(core->id, to), message)) break;
            core->overflowFirst[to] = next;
            core->overflowCount--;
            pushed = 1;
        }
        if (pushed) wake(&cores[to]);
    }
}

/* ============================
   Run queues
   ============================ */

static void ready_fiber(Fiber *next) {
    next->next = NULL;
    if (core->firstFiber == NULL) core->firstFiber = next; else core->lastFiber->next = next;
    core->lastFiber = next;
}

static void ready_actor(Actor *next) {
    next->isReady = 1;
    next->nextReady = NULL;
    if (core->firstActor == NULL) core->firstActor = next; else core->lastActor->nextReady = next;
    core->lastActor = next;

    int32_t load = atomic_load_explicit(&core->load, memory_order_relaxed) + 1;
    atomic_store_explicit(&core->load, load, memory_order_relaxed);
    if (load >= 2 && atomic_load_explicit(&parkedCount, memory_order_relaxed) > 0) {
        /* @HINT: There is more work here than one core can do now, so let a sleeping one come and ask */
        for (int32_t index = 0; index < coreCount; index++) {
            if (atomic_load_explicit(&cores[index].isParked, memory_order_relaxed)) {
                wake(&cores[index]);
                break;
            }
        }
    }
}

static Actor *take_actor(void) {
    Actor *next = core->firstActor;
    if (next == NULL) return NULL;
    core->firstActor = next->nextReady;
    if (core->firstActor == NULL) core->lastActor = NULL;
    atomic_fetch_sub_explicit(&core->load, 1, memory_order_relaxed);
    return next;
}

static void count(_Atomic(uint64_t) *counter) {
    atomic_store_explicit(counter, atomic_load_explicit(counter, memory_order_relaxed) + 1, memory_order_release);
}

/* ============================
   Messages
   ============================ */

static Message *message_of(void *payload) {
    return (Message *) ((char *) payload - MESSAGE_HEADER);
}

void *antro_message_new(Handler handler, int64_t size) {
    Message *message;
    if (size <= SMALL_PAYLOAD && core->spareMessages != NULL) {
        message = core->spareMessages;
        core->spareMessages = message->next;
        core->spareCount--;
    } else {
        size_t space = MESSAGE_HEADER + (size_t) (size <= SMALL_PAYLOAD ? SMALL_PAYLOAD : size);
        message = aligned_alloc(16, (space + 15) & ~(size_t) 15);
        if (message == NULL) antro_out_of_memory();
    }
    memset(message, 0, sizeof(Message));
    message->kind = CALL;
    message->handler = handler;
    message->isLarge = size > SMALL_PAYLOAD;
    memset((char *) message + MESSAGE_HEADER, 0, (size_t) size);
    return (char *) message + MESSAGE_HEADER;
}

static void free_message(Message *message) {
    if (message->isLarge || core->spareCount >= 4096) {
        free(message);
        return;
    }
    message->next = core->spareMessages;
    core->spareMessages = message;
    core->spareCount++;
}

void antro_message_free(void *payload) {
    free_message(message_of(payload));
}

static void to_mailbox(Actor *target, Message *message) {
    target->received[message->fromCore]++;
    if (message->role == STOP) {
        /* @HINT: The work that still waits is not going to be done, so do not wait for it */
        message->next = target->first;
        target->first = message;
        if (target->last == NULL) target->last = message;
    } else {
        message->next = NULL;
        if (target->first == NULL) target->first = message; else target->last->next = message;
        target->last = message;
    }
    if (message->sender != NULL) {
        atomic_fetch_sub_explicit(&message->sender->inFlight, 1, memory_order_release);
        message->sender = NULL;
    }
}

/*
 * Give a message to an actor of this core. After an actor moved, messages can 
 * overtake each other; the numbers put them back in the order of sending.
 */
static void deliver(Actor *target, Message *message, Actor *sender) {
    if (message->sequence != target->received[message->fromCore] + 1) {
        if (sender != NULL) {
            message->sender = sender;
            atomic_fetch_add_explicit(&sender->inFlight, 1, memory_order_relaxed);
        }
        message->next = target->early;
        target->early = message;
        return;
    }
    to_mailbox(target, message);

    for (Message **place = &target->early; *place != NULL;) {
        Message *early = *place;
        if (early->sequence == target->received[early->fromCore] + 1) {
            *place = early->next;
            to_mailbox(target, early);
            place = &target->early;
        } else {
            place = &early->next;
        }
    }
    if (!target->isReady) ready_actor(target);
}

/* Put the running fibre at the end of the queue. */
static void yield_fiber(void) {
    ready_fiber(fiber);
    to_scheduler();
}

static void dispatch(Actor *target, Message *message) {
    message->target = target;
    if (antro_arena->outgoing.first != NULL) message->parcel = antro_seal();
    message->fromCore = core->id;

    Core *home = atomic_load_explicit(&target->home, memory_order_acquire);
    while (home != core && (core->overflowFirst[home->id] != NULL
            || atomic_load_explicit(&queue_between(core->id, home->id)->tail, memory_order_relaxed)
                - atomic_load_explicit(&queue_between(core->id, home->id)->head, memory_order_acquire) == QUEUE_SIZE)) {
        yield_fiber(); /* @HINT: the queue is full; the other core is slower than this one */
        home = atomic_load_explicit(&target->home, memory_order_acquire);
    }

    message->sequence = ++target->sent[core->id];
    count(&core->sent);
    if (home == core) {
        deliver(target, message, actor);
        return;
    }
    if (actor != NULL) {
        message->sender = actor;
        atomic_fetch_add_explicit(&actor->inFlight, 1, memory_order_relaxed);
    }
    push_to(home, message);
}

static Actor *actor_of(void *object) {
    return ((AntroObject *) object)->actor;
}

/* Whether a call on an object has to become a message. */
int32_t antro_is_remote(void *object) {
    Actor *owner = actor_of(object);
    return owner != NULL && owner != actor;
}

void antro_send(void *object, void *payload) {
    dispatch(actor_of(object), message_of(payload));
}

/* The text of a panic that the runtime starts by itself. */
static AntroErr *new_error(const char *format, const char *name) {
    char text[256];
    int length = snprintf(text, sizeof text, format, name);
    AntroStr *message = antro_str_new(text, length);
    AntroErr *error = antro_error_new(message);
    antro_release(message);
    return error;
}

/*
 * Send a message and wait for the reply. 
 *
 * fails: whether the caller can deal with an error. If so it gets a panic of 
 * the other actor as an error; if not, the panic goes on here.
 */
AntroErr *antro_ask(void *object, void *payload, int32_t fails) {
    Actor *target = actor_of(object);
    Message *message = message_of(payload);

    if (actor != NULL) {
        /* @HINT: An actor that waits cannot answer, so a circle of them would wait forever */
        atomic_store(&actor->waitingFor, target);
        Actor *next = target;
        for (int32_t steps = 0; next != NULL && next != actor && steps < 1024; steps++) next = atomic_load(&next->waitingFor);
        if (next == actor) {
            atomic_store(&actor->waitingFor, NULL);
            antro_drop_parcel(&antro_arena->outgoing);
            AntroErr *error = new_error("waiting for `%s` would never end, because it already waits for this actor", target->type->name->data);
            if (fails) {
                error->ejected = 1;
                return error;
            }
            antro_panic(error);
            return NULL;
        }
    }

    message->waiter = fiber;
    dispatch(target, message);
    to_scheduler();
    if (actor != NULL) atomic_store(&actor->waitingFor, NULL);
    antro_adopt(&message->parcel); /* @HINT: the reply was copied for this actor, so it keeps the memory */

    if (message->panicked && !fails) {
        antro_panic(message->error);
        return NULL;
    }
    if (message->panicked) message->error->ejected = 1;
    return message->error;
}

/* ============================
   State cache
   ============================ */

static void note_change(AntroBlock *block, int32_t section) {
    if (actor->changedCount == actor->changedSpace) {
        actor->changedSpace = actor->changedSpace == 0 ? 16 : actor->changedSpace * 2;
        actor->changed = realloc(actor->changed, (size_t) actor->changedSpace * sizeof(AntroBlock *));
        actor->sections = realloc(actor->sections, (size_t) actor->changedSpace * sizeof(int32_t));
        if (actor->changed == NULL || actor->sections == NULL) antro_out_of_memory();
    }
    actor->changed[actor->changedCount] = block;
    actor->sections[actor->changedCount++] = section;
}

/*
 * The write barrier: a part of the state of the running actor is about to 
 * change. The cache already has the old content, except the first time.
 */
void antro_touch(void *object, int64_t from, int64_t length) {
    AntroBlock *block = (AntroBlock *) object - 1;
    if (actor == NULL || !useCache || length == 0) return;

    if (block->size <= SECTION) {
        if (block->stamp == antro_message) return; /* @HINT: made or already noted by this message */
        if (block->shadow == NULL) {
            block->shadow = antro_new(block->size, ANTRO_KIND_STR);
            memcpy(block->shadow, object, (size_t) block->size);
        }
        block->stamp = antro_message;
        note_change(block, 0);
        return;
    }

    if (block->shadow == NULL) {
        if (block->stamp == antro_message) return;
        block->shadow = antro_new(block->size, ANTRO_KIND_STR);
        memcpy(block->shadow, object, (size_t) block->size);
        block->marks = antro_new((block->size / SECTION / 64 + 1) * 8, ANTRO_KIND_STR);
    }
    for (int64_t section = from / SECTION; section <= (from + length - 1) / SECTION; section++) {
        uint64_t bit = UINT64_C(1) << (section % 64);
        if (block->marks[section / 64] & bit) continue;
        block->marks[section / 64] |= bit;
        note_change(block, (int32_t) section);
    }
}

void antro_barrier(void *object) {
    antro_touch(object, 0, ((AntroBlock *) object - 1)->size);
}

/*
 * The last reference to a value is gone. When the value is older than the 
 * message, the state from before the message may still need it, so keep it 
 * until the message is over. 
 *
 * @return whether the value is kept.
 */
static _Thread_local int isFreeing = 0;

int antro_doom(AntroBlock *block) {
    if (block->isDoomed) return 1;
    if (actor == NULL || !useCache || isFreeing) return 0;
    if (block->stamp == antro_message && block->shadow == NULL) return 0; /* @HINT: made by this message */

    if (actor->doomedCount == actor->doomedSpace) {
        actor->doomedSpace = actor->doomedSpace == 0 ? 16 : actor->doomedSpace * 2;
        actor->doomed = realloc(actor->doomed, (size_t) actor->doomedSpace * sizeof(AntroBlock *));
        if (actor->doomed == NULL) antro_out_of_memory();
    }
    block->isDoomed = 1;
    actor->doomed[actor->doomedCount++] = block;
    return 1;
}

/* The message is over, so whatever still has no reference can go. */
static void free_doomed(void) {
    isFreeing = 1;
    for (int32_t index = 0; index < actor->doomedCount; index++) {
        AntroBlock *block = actor->doomed[index];
        block->isDoomed = 0;
        if (block->count == 0) antro_destroy(block + 1);
    }
    actor->doomedCount = 0;
    isFreeing = 0;
}

typedef struct Range {
    AntroBlock *block;
    char *live, *cached;
    int64_t from, to;
} Range;

static Range range_of(int32_t index) {
    AntroBlock *block = actor->changed[index];
    Range range = { block, (char *) (block + 1), block->shadow, (int64_t) actor->sections[index] * SECTION, 0 };
    range.to = block->size - range.from < SECTION ? block->size : range.from + SECTION;
    /* @HINT: Other cores read the type and the actor of an object at any time, and those never change */
    if (range.from == 0 && range.live == (char *) actor->object) range.from = (int64_t) sizeof(AntroObject);
    return range;
}

static void retain_place(void *place, int isAny, void *data) {
    (void) data;
    antro_retain(antro_reference(place, isAny));
}

static void release_place(void *place, int isAny, void *data) {
    (void) data;
    antro_release(antro_reference(place, isAny));
}

/* Bring the cache up to date after a message that went well, or go back to it after a panic. */
static void settle_changes(int goBack) {
    if (goBack) {
        /* @HINT: First count what the old state refers to, so that letting go of the new state frees none of it */
        for (int32_t index = 0; index < actor->changedCount; index++) {
            Range range = range_of(index);
            antro_visit(range.block, range.cached, range.from, range.to, retain_place, NULL);
        }
        for (int32_t index = 0; index < actor->changedCount; index++) {
            Range range = range_of(index);
            antro_visit(range.block, range.live, range.from, range.to, release_place, NULL);
        }
    }
    for (int32_t index = 0; index < actor->changedCount; index++) {
        Range range = range_of(index);
        char *to = goBack ? range.live : range.cached, *from = goBack ? range.cached : range.live;
        memcpy(to + range.from, from + range.from, (size_t) (range.to - range.from));
        int32_t section = actor->sections[index];
        if (range.block->marks != NULL) range.block->marks[section / 64] &= ~(UINT64_C(1) << (section % 64));
    }
    actor->changedCount = 0;
    if (actor->doomedCount > 0) free_doomed();
}

/*
 * A stopped actor never works again, so free its whole arena at once. Only the
 * object itself stays, because others can still refer to the actor.
 */
static void free_state(void) {
    AntroBlock *block = ANTRO_BLOCK(actor->object);
#ifdef ANTRO_CHECK_COUNTS
    /* @HINT: Do it one by one instead, to see whether the counts were right */
    antro_visit(block, actor->object, (int64_t) sizeof(AntroObject), block->size, release_place, NULL);
    free_doomed();
    if (block->shadow != NULL) antro_free_block(ANTRO_BLOCK(block->shadow));
    int64_t left = antro_count_values(antro_arena);
    if (left != 0) fprintf(stderr, "check: %lld values are left in `%s`\n", (long long) left, actor->type->name->data);
#endif
    actor->doomedCount = 0;
    memset((char *) actor->object + sizeof(AntroObject), 0, (size_t) block->size - sizeof(AntroObject));
    block->shadow = NULL;
    block->marks = NULL;
    antro_drop_arena();
}

/* ============================
   Copies for other actors
   ============================ */

typedef struct Copied {
    const void *from;
    void *to;
    int64_t tag;
} Copied;

typedef struct Copies {
    Copied *items;
    int32_t *table; /* @HINT: positions in `items` plus one, found by the address */
    int32_t count, space;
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

static void *copy_block(const void *from) {
    const AntroBlock *source = ANTRO_BLOCK(from);
    int64_t size = source->size;
    AntroBlock *block = ANTRO_BLOCK(antro_new_outgoing(size, source->kind));
    block->elementTag = source->elementTag;
    block->stamp = 0; /* @HINT: belongs to no message yet, so the first change to it is noted */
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
        return copy_block(text);
    }
    if (tag == ANTRO_TAG_STRUCT) {
        const AntroObject *object = from;
        if (object->type->isActor && object->actor != NULL) return from; /* an actor goes by its address */
    }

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

    void *to = copy_block(from);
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

static void *copy_all(void *from, int64_t tag) {
    Copies copies;
    copies.items = copies.few;
    copies.table = NULL;
    copies.count = 0;
    copies.space = 16;
    void *result = copy_one(&copies, from, tag);

    for (int32_t index = 0; index < copies.count; index++) {
        Copied item = copies.items[index];
        if (item.tag == ANTRO_TAG_ARR) {
            AntroArr *array = item.to;
            array->data = copy_block(array->data);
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
    return copy_all(from, tag);
}

void antro_copy_any(AntroAny *value) {
    if (value->tag >= ANTRO_TAG_STR) value->bits = (int64_t) (intptr_t) copy_all((void *) (intptr_t) value->bits, value->tag);
}

/* ============================
   Running an actor
   ============================ */

/* Make an actor. Its fields get their values when it works on its first message. */
void *antro_actor_new(const AntroType *type) {
    Actor *made = calloc(1, sizeof(Actor));
    if (made == NULL) antro_out_of_memory();
    made->sent = calloc((size_t) coreCount * 2, sizeof(uint64_t));
    if (made->sent == NULL) antro_out_of_memory();
    made->received = made->sent + coreCount;
    made->type = type;
    made->maxRestarts = MAX_RESTARTS;
    made->withinSeconds = RESTART_SECONDS;
    made->parent = actor;
    if (actor != NULL) {
        made->nextSibling = actor->firstChild;
        actor->firstChild = made;
    }

    AntroBlock *block = calloc(1, sizeof(AntroBlock) + (size_t) type->size); /* @HINT: outlives every arena */
    if (block == NULL) antro_out_of_memory();
    block->size = type->size;
    block->kind = ANTRO_KIND_OBJECT;
    block->count = -1; /* @HINT: every core can refer to an actor, so nobody counts */
    AntroObject *object = (AntroObject *) (block + 1);
    object->type = type;
    object->actor = made;
    made->object = object;
#ifdef ANTRO_CHECK_COUNTS
    /* @HINT: Lets a leak checker find the actors, which stay until the program ends */
    made->nextMade = atomic_load(&allActors);
    while (!atomic_compare_exchange_weak(&allActors, &made->nextMade, made)) { }
#endif

    uint32_t place = atomic_fetch_add_explicit(&nextHome, 1, memory_order_relaxed) % (uint32_t) coreCount;
    made->arrival = now();
    atomic_store_explicit(&made->home, &cores[place], memory_order_release);
    return object;
}

static void reply(Message *message) {
    Fiber *waiter = message->waiter;
    if (waiter->core == core) {
        ready_fiber(waiter);
        return;
    }
    message->kind = REPLY;
    push_to(waiter->core, message);
}

/* ============================
   Supervision
   ============================ */

/* @NOTE: The same layout as a message for `childFailed (child .Actor, reason .Err) void`. */
typedef struct ChildFailed {
    int64_t unused; /* @HINT: the place of a result */
    void *child;
    AntroErr *reason;
} ChildFailed;

void antro_actor_supervise(void *object, Handler childFailed) {
    actor_of(object)->childFailed = childFailed;
}

void antro_actor_limit(void *object, int32_t maxRestarts, int32_t withinSeconds) {
    Actor *owner = actor_of(object);
    if (maxRestarts < 0 || maxRestarts > LARGEST_LIMIT || withinSeconds < 1) {
        antro_panic(new_error("the restart limit of `%s` needs 0 to 1000 for `maxRestarts` and at least 1 for `withinSeconds`",
            owner->type->name->data));
        return;
    }
    owner->maxRestarts = maxRestarts;
    owner->withinSeconds = withinSeconds;
}

/* Whether this panic is one too many for the restart limit. */
static int note_failure(void) {
    if (actor->maxRestarts == 0) return 1;
    if (actor->failures == NULL) {
        actor->failures = calloc((size_t) actor->maxRestarts, sizeof(int64_t));
        if (actor->failures == NULL) antro_out_of_memory();
    }
    int64_t moment = now();
    int64_t *oldest = &actor->failures[actor->failureCount % actor->maxRestarts];
    int isTooMany = actor->failureCount >= actor->maxRestarts && moment - *oldest < actor->withinSeconds * INT64_C(1000000000);
    *oldest = moment;
    actor->failureCount++;
    return isTooMany;
}

static void send_by_runtime(Actor *target, void *payload, Role role) {
    Message *message = message_of(payload);
    message->role = role;
    dispatch(target, message);
}

static void stop_children(void) {
    for (Actor *child = actor->firstChild; child != NULL; child = child->nextSibling) {
        send_by_runtime(child, antro_message_new(NULL, 0), STOP);
    }
}

/* The running actor is over. Stop everything below it, and tell the one above it. */
static void escalate(AntroErr *reason) {
    stop_children();
    if (actor->parent == NULL) return;
    ChildFailed *news = antro_message_new(NULL, sizeof(ChildFailed));
    news->child = actor->object;
    news->reason = antro_copy(reason, ANTRO_TAG_ERR);
    send_by_runtime(actor->parent, news, CHILD_FAILED);
}

/* Count a failure of the running actor, and say on the error output what comes of it. */
static void judge_failure(const char *goesOn) {
    if (!note_failure()) {
        fprintf(stderr, "  %s\n", goesOn);
        return;
    }
    actor->isStopped = 1;
    fprintf(stderr, "  the actor is stopped, because that was more than %d time%s in %d second%s\n",
        actor->maxRestarts, actor->maxRestarts == 1 ? "" : "s", actor->withinSeconds, actor->withinSeconds == 1 ? "" : "s");
    if (actor->parent == NULL) {
        fputs("  no actor is above it; the rest of the program goes on\n", stderr);
    } else {
        fprintf(stderr, "  `%s`, which started it, is told\n", actor->parent->type->name->data);
    }
}

/*
 * The running actor panicked. It goes on with the state from before the 
 * message, and the message is dropped.
 */
static AntroErr *recover(AntroErr *panic, int isFirst) {
    AntroErr *copy = antro_copy(panic, ANTRO_TAG_ERR);
    antro_release(panic);
    settle_changes(1);
    if (isFirst) {
        actor->isStopped = 1; /* @HINT: the panic goes to the code that called `spawn` */
        return copy;
    }

    char title[256];
    snprintf(title, sizeof title, "panic in actor `%s`", actor->type->name->data);
    fflush(stdout);
    flockfile(stderr);
    antro_report_error(title, copy);
    judge_failure("the actor goes on with the state from before the message");
    funlockfile(stderr);
    return copy;
}

/* An actor below this one gave up, and nothing here deals with that. */
static void take_blame(const ChildFailed *news) {
    fflush(stdout);
    flockfile(stderr);
    fprintf(stderr, "actor `%s` has no `childFailed`, so the failure of `%s` counts as its own\n",
        actor->type->name->data, ((AntroObject *) news->child)->type->name->data);
    judge_failure("the actor goes on");
    funlockfile(stderr);
}

static void drop_message(Message *message) {
    antro_drop_parcel(&message->parcel);
    if (message->role != WORK) return;
    const char *name = actor->type->name->data;
    message->panicked = 1;
    AntroErr *error = new_error("the actor `%s` is stopped", name);
    message->error = antro_copy(error, ANTRO_TAG_ERR);
    message->parcel = antro_seal();
    antro_release(error);
    if (message->waiter != NULL) return;
    flockfile(stderr);
    fprintf(stderr, "a message to the stopped actor `%s` was dropped\n", name);
    funlockfile(stderr);
}

static void run_message(Message *message) {
    antro_message = ++actor->stamp;
    int isFirst = actor->stamp == 1, wasStopped = actor->isStopped;
    void *payload = (char *) message + MESSAGE_HEADER;
    if (message->role == CHILD_FAILED) message->handler = actor->childFailed;

    if (actor->isStopped) {
        drop_message(message);
    } else if (message->role == STOP) {
        actor->isStopped = 1;
        stop_children();
    } else if (message->handler == NULL) {
        take_blame(payload);
        if (actor->isStopped) escalate(((ChildFailed *) payload)->reason);
        antro_drop_parcel(&message->parcel);
    } else {
        if (message->parcel.first != NULL) antro_adopt(&message->parcel);
        AntroErr *error = message->handler(actor->object, payload);
        AntroErr *panic = antro_take_panic();
        if (panic != NULL) {
            message->panicked = 1;
            antro_drop_parcel(&antro_arena->outgoing); /* @HINT: a reply that was not finished */
            message->error = recover(panic, isFirst);
        } else {
            settle_changes(0);
            message->error = error;
            if (isFirst && error != NULL) actor->isStopped = 1; /* @HINT: `init` ejected, so there is no actor */
        }
        if (antro_arena->outgoing.first != NULL) message->parcel = antro_seal();
        if (actor->isStopped) {
            /* @HINT: When it never started, `spawn` already gave the problem to the parent */
            if (isFirst) stop_children(); else escalate(message->error);
        }
    }

    if (actor->isStopped && !wasStopped) free_state();
    if (message->waiter != NULL) {
        reply(message);
    } else {
        if (message->parcel.first != NULL) antro_drop_parcel(&message->parcel); /* @HINT: an error, or a result that nobody wants */
        free_message(message);
    }
    if (actor->doomedCount > 0) free_doomed();
    if (actor->arena.arrived > 0) antro_settle_arrived();
    count(&core->processed);
}

/* What a fibre does for an actor: work on its messages until there are none or its turn is over. */
static void run_messages(void) {
    while (actor->first != NULL && antro_budget > 0) {
        Message *message = actor->first;
        actor->first = message->next;
        if (actor->first == NULL) actor->last = NULL;
        antro_budget -= 20; /* @HINT: so that very short messages end a turn too */
        run_message(message);
    }
}

/* ============================
   Yielding and regions
   ============================ */

/* Called by the program when the budget is used up. */
void antro_yield(void) {
    if (fiber == NULL) return;
    if (regions > 0) {
        yieldAfterRegion = 1;
        antro_budget = BUDGET;
        return;
    }
    /* @HINT: When nobody waits, go on right away; but look for messages from time to time */
    yield_fiber();
}

void antro_yield_now(void) {
    if (fiber != NULL && regions == 0) yield_fiber();
}

int32_t antro_region_depth(void) {
    return regions;
}

void antro_region_enter(void) {
    regions++;
}

static void after_region(void) {
    if (regions > 0 || !yieldAfterRegion) return;
    yieldAfterRegion = 0;
    if (fiber != NULL && antro_panicking == NULL) yield_fiber();
}

void antro_region_leave(void) {
    regions--;
    after_region();
}

void antro_region_reset(int32_t depth) {
    if (regions == depth) return;
    regions = depth;
    after_region();
}

int64_t antro_fiber_cpu_time(void) {
    return fiber == NULL ? 0 : fiber->cpuTime + now() - core->sliceStart;
}

/* ============================
   Waiting: timers and calls that block
   ============================ */

int antro_fiber_sleep(int64_t milliseconds) {
    if (fiber == NULL) return 0;
    fiber->deadline = now() + (milliseconds > 0 ? milliseconds : 0) * 1000000;
    Fiber **place = &core->timers;
    while (*place != NULL && (*place)->deadline <= fiber->deadline) place = &(*place)->next;
    fiber->next = *place;
    *place = fiber;
    atomic_fetch_add(&outsideCount, 1);
    to_scheduler();
    return 1;
}

static int fire_timers(void) {
    if (core->timers == NULL) return 0;
    int64_t moment = now();
    int fired = 0;
    while (core->timers != NULL && core->timers->deadline <= moment) {
        Fiber *due = core->timers;
        core->timers = due->next;
        ready_fiber(due);
        atomic_fetch_sub(&outsideCount, 1);
        fired = 1;
    }
    return fired;
}

static pthread_mutex_t jobLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t jobWake = PTHREAD_COND_INITIALIZER;
static Fiber *firstJob, *lastJob;
static int32_t poolStarted, poolIdle;

static void *pool_loop(void *data) {
    int32_t source = MAX_CORES + (int32_t) (intptr_t) data;
    pthread_mutex_lock(&jobLock);
    for (;;) {
        poolIdle++;
        while (firstJob == NULL) pthread_cond_wait(&jobWake, &jobLock);
        poolIdle--;
        Fiber *waiter = firstJob;
        firstJob = waiter->next;
        pthread_mutex_unlock(&jobLock);

        /* @HINT: The fibre waits, so nobody else uses its arena until the job is done */
        antro_arena = waiter->actor != NULL ? &waiter->actor->arena : &mainArena;
        waiter->work(waiter->workData);
        antro_arena = NULL;
        Core *home = waiter->core;
        waiter->wakeUp.kind = RESUME;
        waiter->wakeUp.waiter = waiter;
        while (!queue_push(queue_between(source, home->id), &waiter->wakeUp)) sched_yield();
        wake(home);
        pthread_mutex_lock(&jobLock);
    }
    return NULL;
}

/* Run something that can block on another thread while the fibre waits. */
int antro_offload(void (*work)(void *), void *data) {
    if (fiber == NULL) return 0;
    fiber->work = work;
    fiber->workData = data;
    fiber->next = NULL;
    atomic_fetch_add(&outsideCount, 1);

    pthread_mutex_lock(&jobLock);
    if (firstJob == NULL) firstJob = fiber; else lastJob->next = fiber;
    lastJob = fiber;
    if (poolIdle == 0 && poolStarted < POOL_THREADS) {
        pthread_t thread;
        if (pthread_create(&thread, NULL, pool_loop, (void *) (intptr_t) poolStarted) == 0) {
            pthread_detach(thread);
            poolStarted++;
        } else if (poolStarted == 0) {
            fatal("cannot start a thread for a call that blocks");
        }
    }
    pthread_cond_signal(&jobWake);
    pthread_mutex_unlock(&jobLock);
    to_scheduler();
    return 1;
}

/* ============================
   Work stealing
   ============================ */

/* Another core asks for work: hand over an actor that waits for its turn, if there is one to spare. */
static void give_actor(Core *thief, Message *request) {
    int64_t moment = now();
    int32_t load = atomic_load_explicit(&core->load, memory_order_relaxed);
    Actor *previous = NULL;

    for (Actor *next = load >= 2 || core->firstFiber != NULL ? core->firstActor : NULL; next != NULL; previous = next, next = next->nextReady) {
        /* @HINT: With messages of its own still on their way it stays, or later ones could overtake them */
        if (moment - next->arrival < MINIMUM_STAY || atomic_load_explicit(&next->inFlight, memory_order_acquire) != 0) continue;

        if (previous == NULL) core->firstActor = next->nextReady; else previous->nextReady = next->nextReady;
        if (core->lastActor == next) core->lastActor = previous;
        atomic_fetch_sub_explicit(&core->load, 1, memory_order_relaxed);

#ifdef ANTRO_STATS
        fprintf(stderr, "move %s from core %d to core %d\n", next->type->name->data, core->id, thief->id);
#endif
        next->arrival = moment;
        request->kind = MOVE;
        request->target = next;
        atomic_store_explicit(&next->home, thief, memory_order_release);
        push_to(thief, request); /* @HINT: from here on the actor belongs to the other core */
        return;
    }
    request->kind = NOTHING_TO_STEAL;
    push_to(thief, request);
}

static int ask_for_work(void) {
    if (core->isStealing) return 1;
    int32_t best = -1, bestLoad = 0;
    for (int32_t turn = 0; turn < coreCount; turn++) {
        int32_t index = (core->nextVictim + turn) % coreCount;
        int32_t load = index == core->id ? 0 : atomic_load_explicit(&cores[index].load, memory_order_relaxed);
        if (load > bestLoad) {
            best = index;
            bestLoad = load;
        }
    }
    if (best < 0) return 0;
    core->nextVictim = (best + 1) % coreCount;
    core->isStealing = 1;
    core->stealRequest.kind = STEAL;
    core->stealRequest.fromCore = core->id;
    push_to(&cores[best], &core->stealRequest);
    return 1;
}

/* ============================
   The event loop
   ============================ */

static int receive(Message *message) {
    switch (message->kind) {
        case CALL: {
            Core *home = atomic_load_explicit(&message->target->home, memory_order_acquire);
            /* @HINT: The actor moved while the message was on its way */
            if (home != core) push_to(home, message); else deliver(message->target, message, NULL);
            return 1;
        }
        case REPLY:
            ready_fiber(message->waiter);
            return 1;
        case RESUME:
            atomic_fetch_sub(&outsideCount, 1);
            ready_fiber(message->waiter);
            return 1;
        case STEAL:
            give_actor(&cores[message->fromCore], message);
            return 1;
        case MOVE:
            core->isStealing = 0;
            ready_actor(message->target);
            return 1;
        default:
            core->isStealing = 0;
            return 0;
    }
}

static int receive_all(void) {
    int found = 0;
    for (int32_t from = 0; from < SOURCES; from++) {
        if (from == coreCount) from = MAX_CORES; /* @HINT: after the cores come the threads for calls that block */
        Queue *queue = atomic_load_explicit((_Atomic(Queue *) *) &queues[from * MAX_CORES + core->id], memory_order_acquire);
        if (queue == NULL) continue;
        Message *message;
        for (int32_t turn = 0; turn < QUEUE_SIZE && (message = queue_pop(queue)) != NULL; turn++) found |= receive(message);
    }
    return found;
}

static int has_input(void) {
    for (int32_t from = 0; from < SOURCES; from++) {
        if (from == coreCount) from = MAX_CORES;
        Queue *queue = atomic_load_explicit((_Atomic(Queue *) *) &queues[from * MAX_CORES + core->id], memory_order_acquire);
        if (queue != NULL && atomic_load_explicit(&queue->head, memory_order_relaxed)
                != atomic_load_explicit(&queue->tail, memory_order_acquire)) return 1;
    }
    return 0;
}

static int run_one(void) {
    Fiber *next = NULL;
    /* @HINT: Take turns between fibres that go on and actors that start, so that neither has to wait for all of the other */
    if (core->firstFiber != NULL && (core->takeFiberNext || core->firstActor == NULL)) {
        next = core->firstFiber;
        core->firstFiber = next->next;
        core->takeFiberNext = 0;
    } else {
        core->takeFiberNext = 1;
        Actor *waiting = take_actor();
        if (waiting == NULL) return 0;
        next = core->spareFibers;
        if (next != NULL) core->spareFibers = next->next; else next = new_fiber(FIBER_STACK);
        next->actor = waiting;
        next->isDone = 0;
    }

    to_fiber(next);
    if (!next->isDone) return 1;
    Actor *finished = next->actor;
    next->isDone = 0;
    if (finished == NULL) return 1; /* @HINT: `begin` is over */
    if (finished->first != NULL) ready_actor(finished); else finished->isReady = 0;
    next->actor = NULL;
    next->next = core->spareFibers;
    core->spareFibers = next;
    return 1;
}

/*
 * Whether everything is done. Every core counts what it sent and what it 
 * finished. When the second is read before the first and both are the same, 
 * there was a moment without any message on its way.
 */
static int is_all_done(void) {
    if (!atomic_load(&mainIsDone)) return 0;
    uint64_t processed = 0, sent = 0;
    for (int32_t index = 0; index < coreCount; index++) processed += atomic_load(&cores[index].processed);
    for (int32_t index = 0; index < coreCount; index++) sent += atomic_load(&cores[index].sent);
    return processed == sent;
}

static uint64_t total_activity(void) {
    uint64_t total = 0;
    for (int32_t index = 0; index < coreCount; index++) total += atomic_load(&cores[index].activity);
    return total;
}

/* Whether every fibre waits for another one. Only the first core asks, when it has nothing to do. */
static int is_stuck(void) {
    uint64_t before = total_activity();
    for (int turn = 0; turn < 2; turn++) {
        if (atomic_load(&parkedCount) != coreCount - 1 || atomic_load(&outsideCount) != 0) return 0;
        for (int32_t from = 0; from < coreCount; from++) {
            for (int32_t to = 0; to < coreCount; to++) {
                Queue *queue = atomic_load((_Atomic(Queue *) *) &queues[from * MAX_CORES + to]);
                if (queue != NULL && atomic_load(&queue->head) != atomic_load(&queue->tail)) return 0;
            }
        }
        sched_yield();
    }
    return total_activity() == before;
}

static void stop_all(void) {
    atomic_store(&isStopping, 1);
    for (int32_t index = 1; index < coreCount; index++) {
        pthread_mutex_lock(&cores[index].lock);
        pthread_cond_signal(&cores[index].wake);
        pthread_mutex_unlock(&cores[index].lock);
    }
}

static void park(void) {
    pthread_mutex_lock(&core->lock);
    atomic_store(&core->isParked, 1);
    atomic_fetch_add(&parkedCount, 1);
    atomic_thread_fence(memory_order_seq_cst);

    if (!has_input() && !atomic_load(&isStopping)) {
        /* @HINT: The last core to fall asleep tells the first one, which decides whether the program is over */
        if (core->id != 0 && atomic_load(&parkedCount) >= coreCount - 1) {
            pthread_mutex_unlock(&core->lock);
            pthread_mutex_lock(&cores[0].lock);
            pthread_cond_signal(&cores[0].wake);
            pthread_mutex_unlock(&cores[0].lock);
            pthread_mutex_lock(&core->lock);
        }
        int64_t wait = core->id == 0 ? 2000000 : 50000000;
        if (core->timers != NULL && core->timers->deadline - now() < wait) wait = core->timers->deadline - now();
        if (wait > 0 && !has_input() && !atomic_load(&isStopping)) {
            struct timespec until;
            clock_gettime(CLOCK_REALTIME, &until);
            until.tv_nsec += (long) (wait % 1000000000);
            until.tv_sec += wait / 1000000000 + until.tv_nsec / 1000000000;
            until.tv_nsec %= 1000000000;
            pthread_cond_timedwait(&core->wake, &core->lock, &until);
        }
    }
    atomic_store(&core->isParked, 0);
    atomic_fetch_sub(&parkedCount, 1);
    pthread_mutex_unlock(&core->lock);
}

/* Tell the processor that this is a waiting loop. */
static void relax(void) {
#if defined(__x86_64__)
    __builtin_ia32_pause();
#elif defined(__aarch64__)
    __asm__ volatile("yield");
#endif
}

static void run_core(void) {
    int64_t idleSince = 0;
#ifdef ANTRO_TSAN
    core->tsan = __tsan_get_current_fiber();
#endif
    while (!atomic_load_explicit(&isStopping, memory_order_acquire)) {
        int worked = receive_all();
        if (core->overflowCount > 0) flush_overflow();
        worked |= fire_timers();
        worked |= run_one();
        if (worked) {
            idleSince = 0;
            count(&core->activity);
            continue;
        }
        if (core->id == 0 && is_all_done()) {
            stop_all();
            return;
        }
        int64_t moment = now();
        if (idleSince == 0) idleSince = moment;
        if (moment - idleSince < spinTime || core->overflowCount > 0) {
            /* @HINT: Not at once, or cores that only wait for an answer would keep asking each other */
            if (coreCount > 1 && moment - idleSince > spinTime / 4) ask_for_work();
            if (spinTime == SPIN_TIME) relax(); else sched_yield();
            continue;
        }
        if (core->id == 0 && is_stuck()) {
            fflush(stdout);
            fputs("fatal: every actor waits for another one, so the program cannot go on\n", stderr);
            _Exit(2);
        }
        park();
        idleSince = 0;
    }
}

static void *core_loop(void *data) {
    core = data;
    run_core();
    antro_leave_core();
    return NULL;
}

static int32_t count_cores(void) {
    const char *wanted = getenv("ANTRO_CORES");
    long found = wanted != NULL ? strtol(wanted, NULL, 10) : sysconf(_SC_NPROCESSORS_ONLN);
    return found < 1 ? 1 : found > MAX_CORES ? MAX_CORES : (int32_t) found;
}

static void pin(Core *which) {
#ifdef __linux__
    long available = sysconf(_SC_NPROCESSORS_ONLN);
    if (coreCount > available) return;
    cpu_set_t allowed, one;
    if (sched_getaffinity(0, sizeof allowed, &allowed) != 0) return;
    for (int cpu = 0, seen = 0; cpu < CPU_SETSIZE; cpu++) {
        if (!CPU_ISSET(cpu, &allowed) || seen++ != which->id) continue;
        CPU_ZERO(&one);
        CPU_SET(cpu, &one);
        pthread_setaffinity_np(which->thread, sizeof one, &one);
        return;
    }
#else
    (void) which; /* @HINT: macOS decides by itself */
#endif
}

int32_t antro_run(void (*setUp)(void), int32_t (*begin)(void)) {
    coreCount = count_cores();
    if (coreCount <= sysconf(_SC_NPROCESSORS_ONLN)) spinTime = SPIN_TIME;
    const char *cache = getenv("ANTRO_STATE_CACHE");
    useCache = cache == NULL || strcmp(cache, "0") != 0;
    if (posix_memalign((void **) &cores, 64, (size_t) coreCount * sizeof(Core)) != 0) antro_out_of_memory();
    memset(cores, 0, (size_t) coreCount * sizeof(Core));
    queues = calloc(SOURCES * MAX_CORES, sizeof(Queue *));
    if (queues == NULL) antro_out_of_memory();
    for (int32_t index = 0; index < coreCount; index++) {
        cores[index].id = index;
        pthread_mutex_init(&cores[index].lock, NULL);
        pthread_cond_init(&cores[index].wake, NULL);
    }

    core = &cores[0];
    core->thread = pthread_self();
    antro_arena = &constantArena;
    setUp();
    antro_keep_constants(&constantArena);
    AntroErr *panic = antro_take_panic();
    if (panic != NULL) return antro_report(panic, NULL);

    mainFunction = begin;
    Fiber *mainFiber = new_fiber(MAIN_STACK);
    ready_fiber(mainFiber);

    for (int32_t index = 1; index < coreCount; index++) {
        if (pthread_create(&cores[index].thread, NULL, core_loop, &cores[index]) != 0) fatal("cannot start a thread for every core");
    }
    for (int32_t index = 0; index < coreCount; index++) pin(&cores[index]);
    run_core();
    for (int32_t index = 1; index < coreCount; index++) pthread_join(cores[index].thread, NULL);
#ifdef ANTRO_CHECK_COUNTS
    antro_arena = &mainArena;
    antro_empty_constants(&constantArena);
    int64_t left = antro_count_values(&mainArena);
    if (left != 0) fprintf(stderr, "check: %lld values are left\n", (long long) left);
    for (Actor *next = allActors; next != NULL; next = next->nextMade) {
        actor = next;
        antro_arena = &actor->arena;
        if (!actor->isStopped) free_state();
    }
#endif
    antro_stop();
    return mainCode;
}
