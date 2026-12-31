# antro

A compiler and runtime project for an experimental programming language called _antro language_ which is still in development. This project is purely educational and full or experimentation (for now) as the language cannot be used for any industry work in its current form. Therefore, the sole aim of this project is to show and teach the skills required of designing computer languages and implementing them. In the future, it will have a different approach to problems that currently plaque very popular, mainstream languages like Go, Rust and Zig. _antro_ will feature hybrid architectures for its' type system and memory management system from languages like Zig, Go and Rust. For instance, a modern design for a **Hybrid Borrow Checker** with a prunned [CF graph](https://www.tutorialspoint.com/compiler_design/compiler_design_control_flow_graph.htm) + [SCIP code graph](https://sourcegraph.com/blog/announcing-scip) sidecar is already in the works (but not yet completed now). Also, _antro_ already spots it's own custom error model (known a **Error Ejection**) based off of Zigs' `try` keyword and Odins' `or_return` syntax semantics. _antro_ has a novel concurrency model based off of [**T.I.N.A**](https://github.com/pmbanugo/tina) which is a thread-per-core isolated shard with bounded limits making use of cooperative scheduling with stackful coroutines that take advantage of automatic cooperative multitasking and compiler-assisted + budget-based yielding (i.e. inserting scheduling points at specific locations within synchronous code so that a shard is never blocked while starving other tasks in the run queue). The most challenging issue with this concurrency model is splitting synchronous execution across multiple event loop ticks on the same shard changes the timing for wall clock accuracy, timing of CPU timing measurements. It would be interesting to write/build an implementation for all these design aspects as part of the compiler and runtime.

The Antro compiler is implemented using a predictive recursive descent parser with a [lookahead of 2 tokens](https://www.quora.com/What-is-a-%E2%80%9Clookahead-operator%E2%80%9D-in-compiler-designs) (at most) and some backtracking to deal with parts of the grammar that aren't left-factored (... to be fixed later on).

### Building And Running This Project

You need two things: **Java 23 or later**, and **`clang` 19 or later**. You don't have to install Maven. The scripts `mvnw` (macOS and Linux) and `mvnw.cmd` (Windows) download the right version of it the first time, so that first run needs an internet connection.

| System | Java and `clang` |
|---|---|
| macOS with [Homebrew](https://brew.sh/) | `brew install openjdk llvm@19` |
| macOS with MacPorts | see the next section |
| Debian and Ubuntu | `sudo apt install clang-19`, and a JDK from [Adoptium](https://adoptium.net/) |
| Windows | `winget install LLVM.LLVM`, and a JDK from [Adoptium](https://adoptium.net/) |

```bash
# check that Java is found, and is new enough
java -version

# remove existing `dist/antro.jar` folder and create empty one
rm -rf ./dist && mkdir -p ./dist 

# build `dist/antro.jar` for your system; on Windows, write `mvnw.cmd` instead of `sh mvnw`
sh mvnw clean package -Djavacpp.platform=linux-x86_64
sh mvnw clean package -Djavacpp.platform=macosx-arm64
sh mvnw clean package -Djavacpp.platform=windows-x86_64

# compile a program and run it
java -jar dist/antro.jar basic_program.antro && ./basic_program

# the same with every check on, and optimized
java -jar dist/antro.jar --build-mode=prod -o basic basic_program.antro

# run the tests (these need `clang`; `ANTRO_CLANG` is for one with another name)
ANTRO_CLANG=clang-19 sh mvnw test -DskipTests=false -Djavacpp.platform=linux-x86_64

# check for duplicate artifact files
sh mvnw dependency:tree -Ddetail=true
```

#### Installing Maven Yourself (Optional)

If you would rather use a Maven of your own, install version 3.9 or later and write `mvn` wherever this page says `sh mvnw`.

| System | Command |
|---|---|
| macOS with Homebrew | `brew install maven` |
| macOS with MacPorts | `sudo port install maven3`, then `sudo port select --set maven maven3` |
| Debian and Ubuntu | `sudo apt install maven` |
| Windows, or anything else | [download it](https://maven.apache.org/download.cgi), unpack it, and add its `bin` folder to the `PATH` |

`mvn -version` shows whether it works, and which Java it uses. Set `JAVA_HOME` when that is the wrong one.

#### Using `antroc`

Besides Java v23+ or later, `antroc` needs `clang` v19 or later. When the `clang` on the PATH is too old, `antroc` looks for one from Homebrew or MacPorts. Use `--clang` when it has another name, and `--emit-ir` to stop after the `.ll` file. `--emit-mir` prints the mid-level IR, and `--optimize` or `--no-optimize` turns the optimizer on or off (NOTE: it is always on with `--build-mode=prod`).

`antroc` keeps what it can use again in a cache: `~/Library/Caches/antro` on macOS, `~/.cache/antro` on Linux and `%LOCALAPPDATA%\antro\cache` on Windows. `ANTRO_CACHE` is for another folder, and `--clean` empties it. Whatever no build has used for 30 days is deleted.

With `--build-mode=dev`, every source file becomes an object file of its own, and a build only makes those again that a change matters to:

| What changed in a file | What is compiled again |
| --- | --- |
| nothing | nothing; the program is only linked |
| a comment, or what a function does | that file |
| a signature, a type, a constant or what it exports | that file, and the files that require it, directly or through others |
| a generic function, or an `impl` that others inherit from | the same, because those files have a copy of its code |
| the fields, functions or traits of an `impl` | the same, and every file whose code depends on them because it uses the trait |

Names and types are still checked in all files, which is quick. A file with a warning about the order in which its code runs, such as one about moves, is compiled every time, so that the warning isn't lost. With the optimizer on, the program is compiled as a whole.

### Building This Project With MacPorts

This section is only for macOS users who install their tools with [MacPorts](https://www.macports.org/). Everyone else, including those who use Homebrew, can follow the section above.

You need Xcode's command line tools, Java and `clang`. Maven doesn't have to be installed, because `mvnw` downloads it.

```bash
# the headers and the linker of macOS, which every clang needs
xcode-select --install

# Java and clang
sudo port selfupdate
sudo port install openjdk23 clang-19

# use this Java (add the line to your shell profile to keep it)
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-23-macports.jdk/Contents/Home

# build `dist/antro.jar` for Apple Silicon; on an Intel Mac, use macosx-x86_64
sh mvnw clean package -Djavacpp.platform=macosx-arm64

# compile a program and run it
java -jar dist/antro.jar basic_program.antro && ./basic_program

# run the tests
ANTRO_CLANG=clang-mp-19 sh mvnw test -DskipTests=false -Djavacpp.platform=macosx-arm64
```

MacPorts calls this clang `clang-mp-19`, so that it doesn't replace the one from Apple. When the `clang` on the PATH is too old, `antroc` finds `clang-mp-19` by itself. To always use it, write `--clang clang-mp-19`, or make it the default:

```bash
sudo port install clang_select-19
sudo port select --set clang mp-clang-19
```

### Maven Wrapper Generation (Optional)

```bash
mvn wrapper:wrapper -Dmaven=3.9.12 -Dtype=script
```

### Grammar Reference
> The [**Regular Grammar**](https://github.com/coolandcodes/antro/blob/master/PARSER_DESIGN_AND_GRAMMAR.md#regular-grammar-productions-rgp-for-antro-scripting-language-tokenizer----ebnf) as details for the **Tokenizer** and the  [**Context-Free Grammar**](https://github.com/coolandcodes/antro/blob/master/PARSER_DESIGN_AND_GRAMMAR.md#context-free-grammar-productions-cfgp-for-antro-scripting-language-parser----ebnf) as production rules for the **Parser** (both written in [EBNF](https://en.wikipedia.org/wiki/Extended_Backus%E2%80%93Naur_form) format) as well as other details of the algorithm used to implement the recursive descent strategy of the parser.

## FrontEnd Design

-  **Tokenizer** (lexical analysis)
-  **Parser**  (syntactic analysis)
-  **Executor** (a concurrent thread-safe blocking queue for passing tokens from the **Tokenizer** to the **Parser**)

>**NOTE**: The end of the frontend compiler phase is marked by the following semantic analysis steps depicted in the diagram below (in the order of the arrows seen). Legend: CFG = Control Flow Graph; AST = Abstract Syntax Tree; MIR = Mid-level Intermediate Representation.
```

			                     Parser
                                                │
          ┌─────────────────────────────────────────────────────────────────────────────────┐
          │                  │                  │                   │                       │
   Scope Resolver  -->  Type Checker  -->  Definite Assignment  -->  Safe Return  -->  Reference Counting + Drop Elaboration
          │                  │                  │                   │                       │
   Visitor (AST)   Visitor (AST->HIR)    Visitor (CFG->MIR)   Visitor (CFG->MIR)     Visitor (CFG->MIR)
```

In the current implementation, the scope resolver and the type checker work on the AST. The AST is then lowered to a mid-level IR (MIR): basic blocks that form a control-flow graph (CFG). Definite assignment, safe return and the other flow checks run on that graph, then the optimizer, and the `LLVM IR` is generated from what is left. The lowering also inserts the reference counting, and the move analysis takes most of it out again (see **Moves** and **Memory** below).

| Check on the CFG | What it finds |
| --- | --- |
| Reachability | code that can never run (a warning) |
| Definite assignment | a variable that is read before it has a value on every path, and a `const x;` that gets a value twice |
| Safe return | a function, `use` block or `match` item that can end without its value |
| Null | a `&.str` used as a `.str` on a path where it was not compared with `null` |
| Moves | a value that is used after it went to a new owner (a warning in this release) |
| `init` | a parent that is not set up exactly once, a field without a value, and `self` used too early |

After `if (x != null) { ... }` the variable `x` can be used as a value that is never null, until something else is assigned to it. This works for local variables; copy a field into one first.

These five rules below are strict _antro_ compiler flags designed to enforce type safety, predictable function contracts, and null-safety (inspired by TypeScript's tsconfig.json flags like `noImplicitReturns` and `strictNullChecks`, combined with **Lua/Roblox Luau** or custom linter conventions around using nil).

#### Safe Return Analysis (Control-Flow Completeness)

This analysis verifies that a function with a non-void (or non-unit ()) return type cannot reach the end of its body without executing a return statement or diverging (e.g., `panic_on`, `eject_on`, infinite loop).

The _antro_ compiler builds a CFG and checks if there is any reachable path from the entry block to the implicit "fallthrough" exit block. • It relies on reachability and never-type (!) analysis. If an if/else block returns in both branches, the join point after the if is marked unreachable, satisfying the check. Missing return statement errors (e.g., Java's `missing return statement` or Rust's `mismatched types: expected i32, found ()`).

#### Definite Assignment Analysis

Definite assignment ensures that a local variable is guaranteed to have a value assigned to it on all possible control-flow paths before any read operation occurs.

It is a classic forward "must" dataflow analysis.

- At variable declaration: State = `Unassigned`.
- At assignment `(x = 5)`: State = `Assigned`.
- At control-flow merge points (e.g., after an `if/else`): The state is the intersection of incoming states (`Assigned` only if Assigned in both branches).

The _antro_ compiler uses this analyses to govern immutability. A `const x;` (immutable) variable can be assigned once if the compiler proves it is `Unassigned` at the point of assignment (preventing reassignment while allowing delayed initialization).

#### Drop / Move Analysis in MIR (Move Semantics Only)

In languages with move semantics and deterministic destruction (like Rust's Mid-level Intermediate Representation, or MIR), the compiler must track ownership to prevent use-after-move and ensure destructors run exactly once. _antro_ will do this so as to keep gabagge collection overhead to a minimum (P.S. _anto_ uses reference counting within its' runtime as an alternative to lifetime annotations used in Rust).

In Rust's MIR, this is split into two phases:

1. **Move Dataflow Analysis**: Tracks "move paths" (including struct fields, like a.b). A variable transitions from `Initialized` to `Moved` upon a move, and back to `Initialized` upon re-assignment.
2. **Drop Elaboratio**n: Uses the results of move analysis to insert explicit Drop terminators into the CFG wherever an `Initialized` variable goes out of scope or is overwritten.

Unlike definite assignment (which rejects code if a state is ambiguous at a merge point), move analysis allows a variable to be moved in one branch of an if and kept alive in the other. When paths merge into an ambiguous state ("maybe initialized"), MIR elaborates the code by injecting a hidden boolean drop flag on the stack to decide at runtime whether to run the destructor.

#### Type Checking (Supporting Safe Return)

Each rule enforces the following constraints:

• **noImplicitReturns**: Requires every code path inside a function that returns a value to explicitly have a return statement. This prevents functions from accidentally falling through to the end and returning undefined or nil implicitly.

• **singleReturnType**: Enforces that a function returns only one consistent type across all exit paths (or prohibits inferred union return types), forcing you to define an explicit return type or unify your return values.

• **noPrimitiveSumTypesReturnType**: Prohibits functions from returning union types (sum types) made up of different primitive types, such as `string | number or boolean | string`. This keeps function signatures predictable and avoids forcing callers to constantly run type guards on primitives.

• **noNilAssignmentToOtherType**: Prevents nil (or `null`/`undefined`) from being assigned to variables declared with a non-nullable type (e.g., assigning nil to a `string` or `number`). This works identically to TypeScript's `strictNullChecks` mode.

• **noNilReturnForOtherType**: Prohibits a function with a non-nullable return type (like `string` or `User`) from returning nil on any execution path, ensuring callers can safely use the returned value without null-checking it first.

In a modern move-aware compiler pipeline (like Rust's MIR):

1. Safe Return ensures the function exits properly without leaking an uninitialized return slot.
2. Definite Assignment (Move Check) runs first to verify the program is valid (by forbidding reads of uninitialized or moved variables).
3. Drop Elaboration runs afterward on the verified CFG to insert the exact drop calls (and runtime drop flags) needed to clean up whatever remains initialized when variables go out of scope or are overwritten.

Finally, every AST node gets a unique sequential ID, generated by an atomic counter. The type checker later uses these IDs to store inferred types in a separate `HashMap<NodeId, Type>` (`NodeId` is a `String`), without ever modifying the AST. This keeps the AST immutable after construction — a small decision that prevents an entire category of subtle bugs.

### What `antroc` Cannot Compile Yet

These are parsed, and rejected with a clear error:

- `.File` values, and `defer` inside a loop
- functions as values for the functions of the runtime, such as `print`; put the call in a function without a name instead

### The Optimizer

It runs on the MIR, before `LLVM` does the general work on registers, loops and arithmetic. Its steps are about what only this compiler knows:

- **Constant folding and propagation**: follows only the paths that can be taken, so code behind a condition that is always false disappears.
- **Dead code elimination**: drops unreachable blocks, values and writes that nobody reads, functions that nobody calls, and calls that have no effect.
- **Panic analysis**: finds the functions that can never panic, and drops the check after every call to them. The same goes for comparisons with `null` whose answer is known.
- **Function inlining**: puts small functions, and those that are called once, in the place of the call.
- **Scalar replacement**: an object that never leaves its function becomes a set of variables, without any memory.
- **Count removal**: reference counting goes where it makes no difference, e.g. one reference more and then one less with nothing in between that could free the value.
- **Stack placement**: arrays, structs, enum items, objects and closures whose size is known, and that never leave their function, lie next to one another on the stack (see **Memory** below).
- **Calls through values**: when it is known which function a value stands for, the call becomes a plain one, which can be inlined. The environment of a closure then turns into variables.
- **Monomorphization**: generic functions and types, and the functions of abstract implementations, get one copy for every set of types. A call on a trait compares the type of the value and then calls a known function, so it can be inlined as well.

`benchmarks/optimizer.antro` and `benchmarks/actors.antro` measure the results.

## Backend Design

Make use of the LLVM C API for IR (intermediate representation) generation via its [Java bindings](https://github.com/bytedeco/javacpp-presets/tree/master/llvm) alongside the **LLVM Module** and **LLVM Context** and then convert the IR to machine code using an `LLVM IR` toolchain.

Finally, `clang` is used to generate native machine code from the `LLVM IR`. Therefore `clang` is a dependency for the _antro_ compiler. It also links in the C runtime from `src/resources/runtime`, whose functions are listed in `signatures.txt`.

<!--
### What is a Regular Grammar ?

-  A regular grammar is the set of all strings generated by a grammar which all contain characters of the alphabet (or other single-character symbols) as defined by that grammar and which result to tokens (terminal symbols).

### What is a Context-Free Grammar ?

- A context-free grammar (CFG) is a set of recursive rewriting rules (or productions) used to generate patterns of strings. A CFG (context-free grammar) consists of the following components: a set of terminal symbols, which are the characters of the alphabet that appear in the strings generated by the grammar as well as a set of non-terminals.
-->

## Sample program written in Antro

```antro

	require: "sys.module/io"; # `print(...)` is defined here
	require: "asserts.module"; # `UNSAFE_isType(...)` is defined here
	require: "errors.module"; # `.Err` trait + the `Error` impl is defined here

	def: MAX 200;

	begin: (void) void ->> .Err
	  # A novel programming language design for error handling (antro)
	  # This uses the concept of "chained exceptions" behind the scenes 
   	  # i.e. within the antro runtime.
	  
	  var error = call: Error::new("Program crashed");
	  
	  var ty = call: UNSAFE_factorUpBy2(MAX) -> eject_on error -> use {
 	    if (error:isEjected) {
	      call: print(f"{error:message} - {error:context:cause}");
	    }
		
  	    call: print("A fatal error occurred");
		
		panic_on error;
	  };
	  
	  call: print(f"{ty}");
	end;

	def: UNSAFE_factorUpBy2(x .int) .int ->> .Err {
	  var y, g = true;
	  var error = call: Error::new("could not factor value by 2");

	   if (x > 0) {
	     y = (x / 2) * 4;
	   } else {
	     g = false;
	   }

	    y = call: UNSAFE_convertToFactor(g, x) -> eject_on error;
	    retn y;
	};

	def: <%IO> UNSAFE_convertToFactor(c .bool, d .int) .int ->> .Err {
	  var error_message_prefix = "Argument type error: ";

	  defer -> guard {
	    call: print("leaving `UNSAFE_convertToFactor(...)` function");
	  }

	  guard {
	     error_message_prefix += "calling `UNSAFE_convertToFactor(..)` ~ ";
	     var next_error_message = "";
	     var error_message = error_message_prefix + "`c` is not a boolean";
	
	     var error = call: Error::new(error_message);
	     call: UNSAFE_isType(c, "boolean") -> eject_on error;
	
	     next_error_message = error_message_prefix + "`d` is not a number";
	
	     var _error = call: Error::new(next_error_message);
	     call: UNSAFE_isType(d, "number") -> eject_on _error;
	  }

	  # before the `retn` (return) statement below executes...
	  # ... we call the invariants below 👇🏾👇🏾
	  
	  # Antro bakes invariants right into the...
	  # ... programming model of the language 💯

	  retn c ? d * 2 : 0; # ternary operator
	};

```

The above program compiles and runs. It is one of the tests, as `tests/resources/programs/readme_sample.antro`.

## Antro Language Design Details

#### Data Types
In _antro_, all data types are prefixed with a `.` (dot) character. The built-in types are as follows:

- `.int` for an integer type
- `.uint8` for an unsigned integer type (8 bits)
- `.uint16` for an unsigned integer type (16 bits)
- `.uint32` for an unsigned integer type (32 bits)
- `.uint64` for an unsigned integer type (64 bits)
- `.float` for a float type
- `.double` for a double type
- `.long` for a long type
- `.ulong` for an unsigned long type
- `.char`  for a signed char type
- `.byte` for an unsigned char type
- `.str` for a string type
- `.bool` for a boolean type
- `.arr<T>` for an array type
- `.anyarray` for an array type containing mixed types
- `.anynumber` for all number types of varying sizes at runtime (i.e. `.int`, `.float`, `.byte`, `.char` `.double`, and `.long`)
- `.anypointer` for all pointer types (including arrays) of varying sizes at runtime
- `.anystruct` for all struct types (pointer or not) of varying sizes at runtime
- `.any` for all conceivable types (pointer or not)
- `.nil` for the value of **null** (i.e. null reference)
- `.Err` for an error type
- `.File` for a file type

#### Module/File Imports
The `require` keyword is used to require/import a module (i.e. a folder) or a single source (i.e. a file) as an implicit dependency. For example, `require: "sys.module/io";` is a statement that requires/imports a folder named **"sys.module"** and a sub folder named **io**. This **sys.module** folder is defined as a standard library entry which directly contain a **root.antro** file. The folder can also contain other _antro_ source files and folders. 

#### Entry Point Definition
The `begin` keyword is used to defined the [**entry point**](https://en.wikipedia.org/wiki/Entry_point) of the _antro_ program. It is completed by the `end` keyword.

#### Other Definitions
The  `def`  keyword is used to define variables in the **global scope** (i.e. outside functions) that cannot be changed. When using `def`, it doesn't matter if the variable is defined in a **global scope** or **local scope**, it will always be a **globally-scoped** variable. Also, variables created with the `def` keyword cannot have their values changed/mutated but only copied into a variable whose value can be changed/mutated. NOTE: Antro makes use of lexical scoping.

#### Variable Creation
The `var` keyword is used to define variables or functions within a **local scope** (i.e. within a function) only. When using the `var` keyword, it matters that it isn't used in a **global scope** (i.e. outside functions) else the _antro_ parser will throw a parse error. Also, variables created with the `var` keyword can have their value changed/mutated. To create constant variables, use the `const` keyword.

A `const` can have any value, but it keeps that value. This includes what is inside it: its fields and elements stay as they are too.

```antro
const user = User[name = "Ada", age = 36];
user:age = 37; # warning: `user` is a `const`, so what is inside it should not change

const scores .int[] = @{ 1, 2 };
call: scores::push(3); # the same warning

var team .str[] = @{ "Ada" };
call: team::push("Grace"); # fine
```

A **global** `const` can never be changed at all, so for a global this is already a compile error. A global cannot be a `var` either. Data that has to change starts as a `var` inside a function, and is passed to the functions that need it.

NOTE: For a `const` inside a function this is a warning in this release, so that there is time to update existing programs. It becomes a compile error in the next one.

#### Moves

Arrays, structs, enum items and objects have **one owner**. When such a value is stored in another variable, field or element, or is returned, it moves there, and the old variable should not be used any more:

```antro
var names .str[] = @{ "Ada" };
var team = names; # the array moves to `team`
call: print(names); # warning: `names` was moved on line 2, so it should not be used here
```

- There is nothing to write for it; the type decides. Numbers, `.bool` and `.char` are copied. Strings, errors, functions, actors, `.any`, `&` types and values behind a trait are shared, and only those are counted while the program runs.
- An argument is only lent to the function, so it can be used after the call.
- What comes from a **global** `const` is copied when it is stored somewhere else, because the global itself can never change.
- A field or an element that is stored somewhere else, as in `const first = items[0];`, stays where it is too, and both share it.

NOTE: Using a value after it was moved is a warning in this release. It still works, because the two then share the value. It becomes a compile error in the next one.

#### Functions As Values

A function can be stored, passed on and returned. Its type starts with `.fn`:

```antro
require: "sys.module/io";
require: "errors.module";

struct Button { title .str, onPress <%IO> .fn(.str) void };

def: double(x .int) .int { retn x * 2; };
def: adder(n .int) .fn(.int) .int { retn def (x .int) .int { retn x + n; }; };

def: map<T, U>(items T[], change .fn(T) U) U[] {
  var found U[] = @{};
  for (item in items) { call: found::push(call: change(item)); }
  retn found;
};

begin: (void)
  call: print(call: map(@{ 1, 2, 3 }, double)); # @{2, 4, 6}

  const addFive = call: adder(5);
  call: print(call: addFive(10)); # 15

  const greeting = "hello";
  const button = Button[title = "ok", onPress = def (text) { call: print(f"{greeting}, {text}"); }];
  call: button:onPress("Ada"); # hello, Ada
end;
```

| Type | What it stands for |
| --- | --- |
| `.fn(.int, .str) .bool` | takes two values and returns one |
| `.fn(void) void` | takes and returns nothing |
| `.fn(.str) .int ->> .Err` | can eject an error, so a call needs `-> eject_on` |
| `<%IO> .fn(.str) void` | is allowed to do I/O |
| `&.fn(.int) .int` | can also be `null` |
| `(.fn(.int) .int)[]` | an array of functions |

A function that returns a function and can eject an error itself needs the `(` and `)` too: `(.fn(.int) .int) ->> .Err`.

`def (x .int) .int { ... }` inside an expression is a function without a name. It can leave out types that the place it is written for already gives. A local function, such as `var add (x .int) .int { ... };`, can be a value as well.

Both can use the variables around them. Such a **closure** gets the values at the moment when it is made, and keeps them:

- Numbers are copied, strings are shared, and arrays, structs and objects move into the closure.
- Nothing that it keeps can change, neither from the inside nor from the outside. When the variable gets another value later, the closure still has the old one.
- When it returns or stores an array or struct that it keeps, that is a copy.
- It can be sent to an actor, which gets a copy of everything in it. Inside an actor, a closure cannot use `self`.
- An object that keeps a closure which uses that same object is a circle (see **Memory**).

#### Multiple Return Values
_antro_ does not have multiple return values. This is a very meticulously determined feature. As time goes on, it will become clear why this decision was made.

#### Object And Array Unpacking/Destructuring
_antro_ does support array and object destructuring just like in JavaScript. However, when dealing with object destructuring specifically, bound functions on implementations (`impl`) cannot be destructured out. On the other hand, array destructuring (or list unpacking) works just like it does in JavaScript and Python.

```antro
struct User { id .int, name .str, tags .str[] };

var { id: user_id, name, ... } = user; # `name` keeps its name; `...` leaves out the other fields
var [first, second, ...rest] = names; # `rest` is an array with what is left
const { tags: [main_tag, ...], ... } = user; # patterns can be inside each other
var [_, y] = point; # `_` skips an element
```

The pattern has to say what it leaves out, so a new field cannot be forgotten: without `...` it is an error when a field is missing. An array has to have exactly as many elements as the pattern, or at least as many when there is a `...`, and the program panics otherwise.

The values of an enum item can be taken apart in a `match` item:

```antro
const text = match (result .Result) {
  .Result of FOUND [name, age] => f"{name} is {age}",
  .Result of MOVED { to: place } => "now at " + place,
  _ => "nothing"
};
```

#### Error Handling - Part 1
The `eject_on` keyword in _antro_ is the equivalent of a [catch block](https://www.geeksforgeeks.org/try-catch-block-in-programming/#what-is-a-catchexcept-block) in other programming languages like C#, Java and JavaScript. _antro_ does not directly use the [try/catch](https://medium.com/@puran.joshi307/how-it-works-try-catch-61e90b18140a)-based model for error handling. It ejects an error from the current stack frame to join other errors that occur higher up on the call stack, forming an error list that can be evaluated inside a `use` block (more on this later). Think of the two blocks as two different safety nets: `pause` only catches **panics**, so ejected errors are handled in `use`. In this way, the [try/catch](https://medium.com/@puran.joshi307/how-it-works-try-catch-61e90b18140a) block [is abstracted away](https://github.com/isocroft/runn) from the source-level (hidden from the programmer) and handled by the _antro_ runtime.

The semantics for `eject_on` here is exactly returning immediately (or ejecting) from a function once an error is encountered (think `throw` in languages like Java and TypeScript). This is based on a novel error model designed for _antro_ called [Error Ejection](https://isocroft.medium.com/designing-a-novel-ergonomic-error-model-besides-an-exception-based-model-2afa3b97198c).

#### Error Handling - Part 2
The  `panic_on` keyword is the _antro_ equivalent of [panic](https://gobyexample.com/panic) keyword in [Golang](https://go.dev/) which triggers abandonment with no way to recover or stop the propagation of the panic yet merely `pause` it using a `pause` block (more on this later).

NOTE: Antro does not support multiple return value
NOTE: Antro compiler has a **build mode** build-flag (i.e. `--build-mode`) on the CLI that relaxes the enforcement of certain compilation rules:

- Using `--build-mode=dev`, any declared yet unused variable does not cause a compilation error
- Using `--build-mode=prod`, any variable declaration where the right-hand side is a non-standard library API/non-literal must be typed
- Using `--build-mode=prod`, any function definition without an `invariants` block causes a compilation error
- Using `--build-mode=dev`, any call to `panic_on` (directly or indirectly) outside of a `use` block does not cause a compilation error
- Using `--build-mode=prod`, any declaration or definition that does not include types will cause a compilation error
- Using `--build-mode=prod`, any expression that requires implicit type coersion will cause a compilation error
- Using `--build-mode=dev`, any expression that requires implicit type coersion will not cause a compilation error

NOTE: Antro only has 2 broad classifications for errors:

- Recoverable Errors
- Non-recoverable Errors

#### Error Handling - Part 3
The `use` keyword is not the _antro_ equivalent of [finally](https://www.w3schools.com/java/ref_keyword_finally.asp) keyword in most C-based programming languages like Java, Python or PHP. However, it is used specifically to recover and try again after a non-panic error has occurred. The `use` block is not meant to be used as another `defer` block where a resource is released (e.g. a lock or allocated memory) or where panics are `pause`d (more on this later) and should not be treated as such. It is simple an inline recovery mechanism that allows the programmer to "try again" to return a valid value or otherwise (in an extreme case) panic or eject using `panic_on` and `eject_on` respectively.

Finally, _antro_ has **checked errors** (a much more constrained and healthy implementation of [Checked Exceptions in Java](https://www.baeldung.com/java-checked-unchecked-exceptions#checked). Checked Errors build on top of **Error Ejection** and ensure that the only error type a function can possibly eject is included in the function signature.

#### Invariants
The `guard` keyword is used to setup [invariants](https://softwareengineering.stackexchange.com/questions/32727/what-are-invariants-how-can-they-be-used-and-have-you-ever-used-it-in-your-pro) within a **local scope** (i.e. within functions). For the design of _antro_, i believe that [invariants](https://softwareengineering.stackexchange.com/questions/32727/what-are-invariants-how-can-they-be-used-and-have-you-ever-used-it-in-your-pro) ought to be baked into the programming model (i.e. the programming language design). In the future, i plan to setup [macros](https://doc.rust-lang.org/book/ch20-05-macros.html) just like they are used in [Rust](https://www.rust-lang.org/) to make the `guard` block shorter and more compact. All function definitions MUST contain a `guard` block else the _antro_ runtime will throw an error.

#### Deferring An Action
The `defer` keyword is the _antro_ equivalent of the [defer](https://gobyexample.com/defer) keyword in [Golang](https://go.dev/). The `defer` keyword in _antro_ works in a very specific set of ways. This includes `defer` being used to execute invariants as a function scope is about to be exited:

```antro
	defer -> guard {
	  # More code goes here...
	}
```

Or `defer` being used to execute a `pause` for a panic:

```antro
	defer {
	  pause (err .Err) {
	    # More code goes here...
	  };
	};
```

Within a `defer` block, trying to access a variable that is in the global scope will result in a compilation error irrespective of the `--build-mode` (see section on **build modes**).

#### Function Output
The `retn` (return) keyword is used to return a value from a function definition or `begin` block.

#### Limiting Scope
The `static` keyword (similar to same in C programming language) is used in _antro_ to limit the lexical scope access of a function or variable within a module source file.

#### Enums, Structs, Implementations And Inheritance
```antro
enum ShipState {
  FLOAT (.uint8) = 2 + 4, # primitive type (.int)
  SINK (.uint8, .str) = 4 # primitive type (.uint8) and reference type (.str)
};

var state .ShipState of SINK = ShipState:SINK # assigns the value of 4

# ----------------------------------------------------------------------

struct LinkedNode<T> {
  next &.LinkedNode<T>, # cannot be null (.LinkedNode)
  value T # any type (.any)
}

enum LinkedList<T=.int> {
  publ ELEM_NODE (.LinkedNode<T>),
  publ NIL (.nil)
}

const last_item .LinkedList<.bool> of ELEM_NODE = [next=null, value=true];

export { .ShipState, .LinkedList, * };
```

Above is a definition of enums in _antro_ inspired mostly by Rust and Java. Actually, C and Go have very weak enum philosophies and so _antro_ rejects both of them. Also, note that enums are also types.

Enums in _antro_ can either be fixed like with Rust or variable depending on how they are constructed. This means that if literals are used in constructing an array of characters (i.e. character buffer) or an array of strings (i.e. a string buffer) or an array of structs (either based on an enum or standalone), then a contigous block of memory is used to store them. This has 2 implications. The first is that there are no pointers and allocations on the heap and the second is that the size of each member of the array can vary.

However, if non-literals (e.g. derived from variables) are used in constructing these arrays, then each member gets a fixed size in a contigous block of memory with padding and alignment with pointers within pointing to locations in the heap.

```antro
require: "sys.module/io"; # `print(...)` is defined here
require: "asserts.module"; # `getType(...)` is defined here

enum Shape_2D {
  Circle ({ radius .double }),
  Rectangle ({ width .double, height .double }),
  Square ({ side .double }),
  Triangle ({ base .double, height .double }),
  Dot ({ x .double, y .double })
}

begin: (void)
  var shapes .Shape_2D[] = @{}; # empty array (dynamic grow-only array)

  call: shapes::push(Shape_2D:Circle[radius=5.1]);
  call: shapes::push(Shape_2D:Rectangle[width=12.6, height=4.0]);
  call: shapes::push(Shape_2D:Square[side=3.5]);
  call: shapes::push(Shape_2D:Triangle[base=2.2, height=6.3]);
end;

def: <%IO> UNSAFE_areaOfShape(shape .Shape_2D) .double ->> .Err {
  const PI = 3.14159;
  const result = match (shape .Shape_2D) {
  	.Shape_2D of Circle => {
	  retn PI * shape:radius * shape:radius;
	},
	.Shape_2D of Rectangle => {
	  retn shape:width * shape:height;
	},
	.Shape_2D of Triangle => {
	  retn (0.5 * shape:base) * shape:height;
	},
	_ => {
	  call: print(f"`areaOfShape(...)` called with no way to handle: {call: getType(shape)}");
	  retn 0.0;
  	}
  };
  retn result;
};

export { .Shape_2D, Shape_2D, UNSAFE_areaOfShape };
```

The `struct` keyword is used to create structs in _antro_ just like in Go, C, Odin and Zig. However, the only novel thing is that _antro_ implements is inheritance of an  abstract implementation (`impl`) and also a struct. Inheritance in _antro_ is restricted to `struct`s as well as `impl`s (that cannot be instantiated - i.e. they are `abstract`). In _antro_, any non-abstract implementation (`impl`) cannot be inherited from.

```antro
	# A single concrete type struct (think `dict` type in Python)
	
	struct Student {
	  name .str,
	  grade .char,
	  age .uint8,
	};

	var student .Student = [name = "Patrick", grade = 'A', age = 11]; # no compiler error
	static const grad_student = Student[name = "Efosa", grade = 'B', age = 23]; # no compiler error
```

```antro
	# A single abstract type trait (think `interface` in TypeScript or Java)
	
	trait Person {
	  inherits Student { name };
	  
	  isOld .bool,
   	  walk (void) void ->> .Err
	};

	# A single abstract implementation (think `abstract` class in PHP or Java but with several differences)
	impl abstract Me on Person {
	  init ($age .uint8) void {
		priv |> age = $age;
		priv |> isOld = false; # Compilation error: The field "old" is defined on the trait as public visibility (i.e. "publ") but here it is reset to private (i.e. "priv")
		publ |> name = "Gideon Omah";
	  }
	  
	  entry (self&) {
	  	var error = call: Error::new("could not walk");
	  	call: self::walk() -> eject_on error -> use { };
	  }
	  
	  priv |> self&: walk (void) void ->> .Err { # Compilation error: Cannot set the `walk` bound function to a visibility of private (i.e. "priv"). It is public by default
	  	call: print("walk, " + self:name);
	  }
	};

	var me .Person = call: Me::new(23); # Compilation error: This occurs since `impl abstract Me on Person` is abstract
```

Everything that a trait asks for is always `publ`. A trait or an abstract `impl` cannot be created; an `impl` inherits from abstract ones by listing them after `on`, next to its traits:

```antro
require: "sys.module/io";
require: "errors.module";

struct Student { name .str, grade .char };

trait Person {
  inherits Student { name };

  isOld .bool,
  walk (void) void ->> .Err
};

impl abstract Me on Person {
  init ($age .uint8) void {
    priv |> age = $age;
    publ |> isOld = $age > 60;
    publ |> name = "Gideon Omah";
  }

  publ |> self&: walk (void) void ->> .Err {
    var error = call: Error::new("too young to walk alone");
    if (self:age < 3) { eject_on error; }
    call: print("walk, " + self:name);
  }
};

impl Runner on Me {
  inherits { walk, name, isOld }; # what the outside can use; `{ * }` passes on everything

  init ($age .uint8, $speed .int) void {
    call: super::init($age); # once on every path, before anything else
    priv |> speed = $speed;
  }

  publ |> self&: run (void) .str { retn f"{self:name} runs at {self:speed}"; }
};

begin: (void)
  const runner = call: Runner::new(23, 12);
  call: print(call: runner::run());

  const person .Person = runner; # `Runner` passes on every member of the trait
  var error = call: Error::new("could not walk");
  call: person::walk() -> eject_on error -> use { call: print(error:context:cause); };
end;
```

- Traits that are listed together cannot share the name of a field or function.
- A name in `inherits { ... };` has to come from exactly one parent. Without the block nothing is passed on, but the child itself can still use the public members of its parents through `self`.
- A child cannot define a public name of a parent again. Also, private names never clash.
- When a parent has an `init`, the child calls `super::init(...)` exactly once, before it uses `self` or sets a field. `super::entry()` runs the `entry` of the parent, at most once. With more than one such parent, `super:Me::init(...)` says which.
- `new` runs `init` and then `entry`.

#### Generics

```antro
require: "sys.module/io";

struct Pair<A, B=.str> { first A, second B };

def: first<T>(items T[], fallback T) T {
  if (call: items::length() == 0) { retn fallback; }
  retn items[0];
};

def: make<T>(size .int) T[] {
  var items T[] = @{};
  for (_i in 0..size) { call: items::push(0); }
  retn items;
};

begin: (void)
  call: print(call: first(@{ "a", "b" }, "none")); # `T` is `.str`
  call: print(call: make<.long>(3)); # nothing shows what `T` is, so say it
  const pair = Pair[first = 1.5, second = true];
  call: print(pair:first);
end;
```

A generic function is checked for every set of types that it is used with, and an error names the call that caused it. `def`, local and `impl` functions can be generic, but the functions of a trait cannot.

#### Collections

`"collections.module"` has hash maps, deques, ring buffers and trees. They are written in _antro_, and keep everything in arrays in which items refer to each other by **index**, not by pointer. So one collection is a few blocks of memory, and freeing it doesn't take a walk along its items.

```antro
require: "sys.module/io";
require: "collections.module";

begin: (void)
  var ages = call: newHashMap<.str, .int>(0); # 0: grows when it has to
  call: mapSet(ages, "Ada", 36);
  call: print(call: mapGet(ages, "Grace", -1)); # -1, because she isn't in there
  for (name in ages:keys) { call: print(name); }

  var line = call: newDeque<.str>(16); # never more than 16, and on the stack if it stays in this function
  call: pushBack(line, "second");
  call: pushFront(line, "first");
  call: print(call: popFront(line));

  var latest = call: newRingBuffer<.int>(3); # the oldest item makes room for a new one
  for (i in 10) { call: ringPush(latest, i); }
  call: print(call: ringAt(latest, 0)); # 7

  var words = call: newTree<.str, .int>(0); # keeps its keys in order
  call: treeSet(words, "pear", 4);
  call: treeSet(words, "fig", 3);
  for (index in call: treeIndices(words)) { call: print(words:keys[index]); } # fig, pear
end;
```

| Type | Functions |
| --- | --- |
| `.HashMap<K, V>` | `mapSet`, `mapGet`, `mapHas`, `mapIndexOf`, `mapRemove`, `mapLength`, `mapClear` |
| `.Deque<T>` | `pushBack`, `pushFront`, `popBack`, `popFront`, `dequeAt`, `dequeLength` |
| `.RingBuffer<T>` | `ringPush`, `ringPop`, `ringAt`, `ringLength` |
| `.Tree<K, V>` | `treeSet`, `treeGet`, `treeHas`, `treeIndexOf`, `treeRemove`, `treeLength`, `treeFirst`, `treeLast`, `treeIndices` |

- The number that every `new...` function takes is the limit. A full collection panics when something is added, apart from a ring buffer.
- `mapIndexOf`, `treeIndexOf`, `treeFirst` and `treeLast` give an index for `keys` and `values`, or -1. **It is only good until the next change**, because the last item takes the place of one that is removed.
- Keys of a hash map can be numbers, `.bool`, `.char`, strings and enum items. Keys of a tree can be whatever `<` works on.

`"sys.module/memory"` has what they are made with: `emptyArray<T>(limit)`, `zeros(count)` and `hash(value)`.

#### Actors

```antro
require: "actors.module"; # the trait `Actor`
require: "sys.module/io";
require: "errors.module";

impl Counter on Actor {
  init ($start .int) void { priv |> count = $start; }

  publ |> self&: add (amount .int) void { self:count += amount; }
  publ |> self&: total (void) .int { retn self:count; }

  publ |> self&: FATAL_spoil (void) void {
    self:count = 0;
    var error = call: Error::new("something went wrong");
    panic_on error;
  }
};

begin: (void)
  const counter = call: Counter::spawn(10); # starts an actor; `Counter::new(10)` makes an ordinary object
  call: counter::add(5); # sends a message and goes on
  call: counter::FATAL_spoil();
  call: print(call: counter::total()); # waits for the reply: 15
end;
```

- An actor works on one message at a time. Calls to `void` functions return at once; the others make the calling fibre wait, and so do functions with `->> .Err`.
- Arguments and replies are copied, and the fields of an actor cannot be read from outside, so actors never share memory that can change. An actor cannot use a global array, struct or other value that can change either.
- **A panic does not end the program.** The supervisor of the core gives the actor back the state from before the message, reports the panic on the error output and drops the message. A caller that waits gets the panic as an error if the function has `->> .Err`, and as a panic otherwise. After more than 3 panics in 5 seconds the actor is stopped (see below). A panic in `init` or `entry` goes to the code that called `spawn`.
- **The state cache** makes that cheap. The runtime keeps a second copy of what the actor changes, and only brings the changed structs, and 4 KB sections of arrays, up to date after each message.
- There is one thread per core, with a queue for every ordered pair of cores. A fibre lets others run after about 4,000 loop turns and recursive calls, except between `synchronize_on: x;` and `release_on: x;`. I/O and messages are compile errors there. `yield_if_needed;` yields at once.
- A core without work takes over whole actors, with their mailbox and cache, between two messages. Messages from one actor to another still arrive in order.
- Reading and writing files, `readLine` and `sleep` only stop the fibre that calls them. `fiber_cpu_time()` in `"sys.module/time"` gives the time in nanoseconds that the fibre itself has been running.
- The program ends when `begin` is done and no messages are left. Actors that wait for each other in a circle get a panic instead of waiting forever.

Actors need Linux or macOS on x86-64 or arm64. `ANTRO_CORES=2` limits the number of cores when the program runs.

##### Restart limits and supervisors

An actor that keeps failing must not restart forever. The actor that calls `spawn` is the parent of the new one, and this is what happens when an actor panics too often:

1. The actor gives up. It stops, together with every actor below it.
2. Its parent is told, through the trait `Supervisor`. It can start a new one, or go on without it.
3. A parent without that trait takes the failure as a panic of its own. So it counts for the parent's limit, and can go further up.
4. When no actor is above it, the failure is reported on the error output, and the rest of the program goes on.

```antro
require: "actors.module";
require: "sys.module/io";
require: "errors.module";

impl Worker on Actor, RestartLimit {
  init (void) void {
    publ |> maxRestarts = 1; # stop at the second panic
    publ |> withinSeconds = 10;
  }
  publ |> self&: FATAL_work (void) void { var error = call: Error::new("broken"); panic_on error; }
};

impl Boss on Actor, Supervisor {
  init (void) void { priv |> worker = call: Worker::spawn(); priv |> started = 1; }
  publ |> self&: childFailed (child .Actor, reason .Err) void {
    if (child == self:worker) { self:worker = call: Worker::spawn(); self:started += 1; }
  }
  publ |> self&: give (void) void { const worker = self:worker; call: worker::FATAL_work(); }
  publ |> self&: count (void) .int { retn self:started; }
};
```

#### Memory

The compiler counts references. Every string, array, struct, enum item, object and error has a count, and is freed when the last reference to it goes away. There is nothing to write for that, and it is the same in every build mode.

- A variable, a field and an element own what they hold. Arguments still belong to the caller, and a result belongs to the caller too, so most calls count nothing.
- When a function ends early, through `retn`, `eject_on` or a panic, whatever it still holds is freed after its `defer` blocks.
- After a panic in an actor, the counts go back together with the state.

With the optimizer on, what never leaves its function doesn't need any of that. It goes **on the stack**, in one piece: an array of structs is the array, its elements and its structs in a row. That goes for arrays with a known number of elements that cannot grow, for structs, enum items, objects and closures, and for collections with a limit that is known while compiling. Everything else goes to an arena:

- an array that grows, such as `.int[]` with a `push`
- what a function returns, stores in something that others have, or sends to an actor
- what is made in a loop, and still used in the next turn
- what is made in a function that can call itself, and whatever takes a function over 4 KB, because the stack of an actor is small

The runtime takes the memory from **arenas**. `begin` has one, and so has every actor. An arena belongs to one core at a time, so neither allocating nor counting needs a lock, and it moves along when an actor does.

- New values go one after the other into chunks of 512 bytes to 32 KB. A freed place is used again for a value of the same size, and a chunk goes back as soon as nothing in it is used.
- The copies in a message have chunks of their own, which the receiver takes over.
- When an actor stops, its whole arena goes at once.

**Values that refer to each other in a circle are not freed one by one**, because their counts never get to 0. Inside an actor they go when the actor stops, and in `begin` when the program ends. Set one of the references to `null` to free them earlier. The few hundred bytes that identify an actor also stay until the program ends, because any other actor may still refer to it.

## License 

This is released under the MIT license.

## Design Inspiration

_antro_ language design was inspired by 11 languages: C, Goose, Go, Zig, Python, PHP, Java, Odin, Lua, Rust and TypeScript all combined.






