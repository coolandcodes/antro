# TOKENIZER DEVELOPMENT STANDARD

- Token families available (identifier, keyword)

- All tokens that have type as "keyword" will always have the name of the token equal to its' image.

- All tokens must be resolve to either exactly one terminal or sequence of terminals (on the right hand side) and never sequence of non-terminals or terminals and non-terminals

- (variable) tokens will belong to "identifier" family, (if), (while), (for), (switch), (do), (void), (null), (export), (module), (case), (retn) tokens will belong to "keyword" family.


# PARSER DEVELOPMENT STANDARD

>This parser is an LL parser (top-down) that looks at most 2 tokens ahead to choose between alternatives, and backtracks where 2 tokens are not enough. The CFG tries as much as possible to avoid direct left-recursion and an ambiguous leftmost derivation of the parse-tree for the production rule of any given LHS non-terminal.

- All choice points in any CFG non-terminal production will have conditional expectation for failure (i.e. throwing a Parse Error / Exception when the token consumed doesn't match the production expansion from the grammar at that point)

- All CFG non-terminal productions with no choice points in their definition will fail unconditionally when they are in conflict with the order of token from the tokenizer.

- The tokenizer will have a "lookAheadToken" method - (this will return the next yet-to-be-consumed token which is the exact token in line to be retrieved by the parser)

- "setExpectationWithMessage" / "setExpectationForToken" Parser method `parse()` should throw "ParseException"

- "advance" Parser method should throw "UnexpectedEndOfInputException" 

- "expect" Parser method will utilize "lookAheadToken" Tokenizer method
  
- "check" Parser method will return true only when `peek()` returns a Token that matches any expectation

- - Only call "matchAny" on token "follow points" and "choice points" 

- Only call "expect" on when a token is to be matched to validate grammar 

- If a CFG production definition starts with a call to another CFG non-terminal production definition, descent (recursive) through other production rule and terminate at a terminal.


### ANTRO LANGUAGE GRAMMAR DETAILS

Regular Grammar Productions (RGP) for ANTRO programming language (TOKENIZER) -- EBNF
==================================================================================

#### Use [this EBNF meta-syntax defintion](https://en.wikipedia.org/wiki/Extended_Backus%E2%80%93Naur_form) to read the productions below

(* The list of all valid tokens for Antro Language - A purely functional language without much OOP *)

- pound := "$" ; (* used in variable token definition *)

- hash := "#" ;

- opencue := "[" ;

- closecue := "]" ;

- uscore := "_" ;

- lt := "<" ;

- gt := ">" ;

- dquote := "\"" ; 

- squote := "'" ;

- cursor := ":" ;

- joiner := cursor, cursor ;

- terminator := ";" ;

- openbracket := "(" ;

- closebracket := ")" ;

- openbrace := "{" ;

- closebrace := "}" ;

- dot := "." ;

- digit := "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9" ;

- hexdigit := "0" | digit | "a" | "b" | "c" | "d" | "e" | "f" | "A" | "B" | "C" | "D" | "E" | "F" ;

- number := ( "0" | digit ), { "0" | digit } | "0x", hexdigit, { hexdigit } ;

- letter := "a" | "b" | "c" | "d" | "e"  | "f" | "g"  | "h" | "i"  | "j" | "k"  | "l" | "m"  | "n" | "o"  | "p" | "q"  | "r" | "s"  | "t" | "u"  | "v" | "w"  | "x" | "y"  | "z" | "A"  | "B" | "C"  | "D" | "E"  | "F" | "G"  | "H" | "I"  | "J" | "K"  | "L" | "M"  | "N" | "O"  | "P" | "Q"  | "R" | "S"  | "T" | "U"  | "V" | "W"  | "X" | "Y"  | "Z" ;

- letterordigit := "0" | digit | letter ;

- plus := "+" ;

- minus := "-" ;

- multiply := "*" ;

- divide := "/" ;

- modulo := "%" ;

- match := "match" ;

- static := "static" ;

- sync := "synchronize_on" ;

- release := "release_on" ;

- yield := "yield_if_needed" ;

- assignmentoperator := "=" ;

- loadedassignmentoperator := [ minus | plus | multiply | divide | modulo ], assignmentoperator ;

- int := number ;

- exponent := ( "E" | "e" ), [ minus | plus ], ( "0" | digit ), { "0" | digit } ;

- float := [ ( "0" | digit ), { "0" | digit } ], dot, ( "0" | digit ), { "0" | digit }, [ exponent ] | ( "0" | digit ), { "0" | digit }, exponent ; (* the `e` is needed: `1.5-3` is a subtraction *)

- pipe := "|" ;

- and := "&" ;

- EOF := "\0" ;

- if := "if" ;

- new := "new" ;

- end := "end" ;

- void := "void" ;

- null := "null" ;

- type := ".int" | ".uint8" | ".uint16" | ".uint32" | ".uint64" | ".float" | ".double" | ".long" | ".ulong" | ".char" | ".byte" | ".str" | ".bool" | ".arr" | ".nil" | ".anyarray" | ".anynumber" | ".anypointer" | ".anystruct" | ".any" | errtype | ".File" ; (* the whole word is read before it is looked up *)

- errtype := ".Err" ;

- fntype := ".fn" ;

- usertype := dot, identifier ; (* no space in between, e.g. `.ShipState` *)

- question := "?" ;

- range := dot, dot ;

- selfref := "self", and ;

- super := "super" ;

- visibility := "priv" | "publ" ;

- defer := "defer" ;

- require := "require" ;

- inherits := "inherits" ;

- pause := "pause" ;

- impl := "impl" ;

- binder := "on" ;

- def := "def" ;

- invariants := "guard" ;

- switch := "switch" ;

- else := "else" ;

- elif := "elif" ;

- for := "for" ;

- begin := "begin" ;

- do := "do" ;

- while := "while" ;

- break := "break" ;

- case := "case" ;

- default := "default" ;

- abstract := "abstract" ;

- oeject := "eject_on" ;

- opanic := "panic_on" ;

- hook := "use" ;

- call := "call" ;

- continue := "continue" ;

- struct := "struct" ;

- trait := "trait" ;

- export := "export" ;

- aliaser := "as" ;

- retn := "retn" ;

- var := "var" ;

- const := "const" ;

- enum := "enum" ;

- module := "package";

- of := "of";

- in := "in";

- whitespace := "\f" | "\t" | "\r" | "\n" | "\b" | " " | ?? ;

- annotation := modulo, modulo ;

- incrementarithmeticunaryoperator := plus, plus ;

- decrementarithmeticunaryoperator := minus, minus ;

- arithmeticbinaryoperators := multiply | divide | modulo | plus | minus ;

- bitwiseoperators := pipe | and | lt, lt | gt, gt ;

- logicalunaryoperator := "!" ;

- stringformatprefix := "f" ;

- orlogicalbinaryoperator := pipe, pipe ;

- andlogicalbinaryoperator := and, and ;

- comparisonoperator :=  gt, [ assignmentoperator ] | lt, [ assignmentoperator ] ;

- relationaloperator := ( assignmentoperator | logicalunaryoperator ), assignmentoperator, [ assignmentoperator ] ;

- ace := "@" ;

- cons := "|>" ;

- boolean := "true" | "false" ;

- link := "->" ;

- signlink := "->>" ;

- rest := "..." ;

- directed := "=>" ;

- comma := "," ;

- allchars := whitespace | [ letterordigit | lt | gt | opencue | closecue | question | pipe | and | cursor | terminator | hash | pound | dquote | squote | logicalunaryoperator | relationaloperator | ace | multiply | divide | modulo | comma | uscore | plus | minus | assignmentoperator | openbracket | openbrace | closebracket | closebrace | dot ]

- escape := "\\", ( "n" | "t" | "r" | "b" | "f" | "0" | "\\" | dquote | squote | openbrace | closebrace | "u", hexdigit, hexdigit, hexdigit, hexdigit ) ;

- string := dquote, { allchars - dquote | escape }, dquote | squote, { allchars - squote | escape }, squote ;

- formattedstring := stringformatprefix, string ; (* what is between `{` and `}` is an `assignment` *)

- identifier := ( pound | letter | uscore ), {  letterordigit | uscore  } ;

- comment := hash, { allchars - "\n" }, "\n" | ( divide, multiply ), { allchars - ( multiply, divide ) }, ( multiply, divide ) ;


Context Free Grammar Productions (CFGP) for ANTRO programming language (PARSER) -- EBNF
=====================================================================================
(* This is the list of all production rules *)

- numericliteral   := int | float ;

- stringliteral    := string | formattedstring ;

- literal          := numericliteral | string | boolean | null ;

(* ---- Types ---- *)

- dimensions       := { opencue, [ assignmentoperator, int ], closecue } ; (* `.str[]` has any length; `.uint8[=2]` holds at most 2 *)

- functiontype     := [ effectmarker ], fntype, openbracket, ( void | typename, { comma, typename } ), closebracket, ( typename | void ), [ signlink, errtype ] ; (* `->> .Err` belongs to the innermost function type *)

- typename         := [ and ], ( functiontype | openbracket, typename, closebracket, dimensions | ( type | usertype | identifier ), [ lt, typename, { comma, typename }, gt ], dimensions ) ;

- typeparameters   := lt, identifier, [ assignmentoperator, typename ], { comma, identifier, [ assignmentoperator, typename ] }, gt ;

- fielddecl        := identifier, typename ;

- fielddecllist    := fielddecl, { comma, fielddecl }, [ comma ] ;

- structure        := struct, identifier, [ typeparameters ], openbrace, fielddecllist, closebrace ;

- enumitemtuple    := openbracket, typename, { comma, typename }, closebracket ;

- enumitemstruct   := openbracket, openbrace, fielddecllist, closebrace, closebracket ;

- enumitem         := [ visibility ], identifier, [ enumitemtuple | enumitemstruct ], [ assignmentoperator, ternary ] ;

- enumeration      := enum, identifier, [ typeparameters ], openbrace, enumitem, { comma, enumitem }, [ comma ], closebrace ;

- parameters       := openbracket, [ void | identifier, [ typename ], { comma, identifier, [ typename ] } ], closebracket ;

- returnsignature  := [ typename | void ], [ signlink, errtype ] ;

- boundfn          := identifier, parameters, returnsignature ;

- inheritanceblock := inherits, identifier, openbrace, ( multiply | identifier ), { comma, ( multiply | identifier ) }, closebrace, terminator ;

- traitblock       := [ inheritanceblock ], ( fielddecl | boundfn ), { comma, ( fielddecl | boundfn ) }, [ comma ] ;

- traitform        := trait, identifier, openbrace, traitblock, closebrace ;

(* ---- Expressions, from the loosest to the tightest ---- *)

- assignment       := place, loadedassignmentoperator, assignment | ternary ;

- ternary          := logical_or, [ question, assignment, cursor, ternary ] ;

- logical_or       := logical_and, { orlogicalbinaryoperator, logical_and } ;

- logical_and      := equality, { andlogicalbinaryoperator, equality } ;

- equality         := relational, { relationaloperator, relational } ;

- relational       := bitwise, { comparisonoperator, bitwise } ;

- bitwise          := additive, { bitwiseoperators, additive } ;

- additive         := multiplicative, { ( plus | minus ), multiplicative } ;

- multiplicative   := unary, { ( multiply | divide | modulo ), unary } ;

- unary            := ( logicalunaryoperator | minus | plus ), unary | increment_prefix | decrement_prefix | postfix | suffixed ;

- increment_prefix := incrementarithmeticunaryoperator, place ;

- decrement_prefix := decrementarithmeticunaryoperator, place ;

- postfix          := place, ( incrementarithmeticunaryoperator | decrementarithmeticunaryoperator ) ;

- place            := identifier, { fieldaccess | element } ; (* what can be assigned to *)

- fieldaccess      := cursor, identifier ; (* no space around the `:`, e.g. `error:message`; that tells it from the `:` in `case a: b` and `c ? a : b` *)

- element          := opencue, assignment, closecue ;

- suffixed         := primary, { fieldaccess | element | structliteral } ;

- structliteral    := opencue, ( fieldinit, { comma, fieldinit } | assignment, comma, assignment, { comma, assignment } ), closecue ; (* e.g. `Student[name = "Efosa"]` *)

- fieldinit        := identifier, assignmentoperator, assignment ;

- anonymousfunction := def, [ effectmarker ], parameters, returnsignature, scopeblock ; (* a function that is a value; types that the place it is written for already gives can be left out *)

- primary          := anonymousfunction | literal | formattedstring | identifier | expressionsgroup | array | structliteral | trialexpression | matchexpression ;

- expressionsgroup := openbracket, assignment, closebracket ;

- array            := ace, openbrace, [ assignment, { comma, assignment }, [ comma ] ], closebrace | opencue, closecue ;

- typearguments    := lt, typename, { comma, typename }, gt ; (* the types of one call to a generic function; they can be left out when the arguments show them *)

- supercallee      := super, [ cursor, identifier ], joiner, ( "init" | "entry" ) ; (* the identifier names the parent, when more than one has an `init` or `entry` *)

- callexpression   := call, cursor, ( supercallee | place | [ place, joiner ], ( identifier | new ), [ typearguments ] ), openbracket, [ assignment, { comma, assignment } ], closebracket ; (* a `place` without a `joiner` is a field or an element that holds a function *)

- trialexpression  := callexpression, [ link, oeject, identifier, [ link, hook, scopeblock ] ] ; (* `retn` in the `use` block gives the value of the call *)

- matchpattern     := usertype, [ of, identifier ], [ pattern ] | typename, [ pattern ] | unary ; (* the identifier `_` matches everything *)

- matchitem        := matchpattern, directed, ( scopeblock | openbrace, assignment, closebrace | assignment ) ; (* `retn` in the block gives the value of the item *)

- matchexpression  := match, openbracket, identifier, typename, [ of, identifier ], closebracket, openbrace, matchitem, { comma, matchitem }, [ comma ], closebrace ;

(* ---- Statements ---- *)

- patternfield     := identifier, [ cursor, patternitem ] ; (* `id: user_id` takes the field `id` under another name *)

- patternitem      := identifier | pattern ; (* the identifier `_` skips an element *)

- pattern          := openbrace, patternfield, { comma, patternfield }, [ comma, rest ], closebrace | opencue, patternitem, { comma, patternitem }, [ comma, rest, [ identifier ] ], closecue ;

- destructuring    := ( var | const ), pattern, assignmentoperator, assignment, terminator ;

- declsolution     := identifier, [ typename, [ of, identifier ] ], [ assignmentoperator, assignment ] ;

- simpledeclunit   := [ static ], ( var | const ), declsolution, { comma, declsolution }, terminator ;

- declstatement    := simpledeclunit | ( structure | enumeration | traitform ), [ terminator ] ;

- expressionstatement := ( place, loadedassignmentoperator, assignment | postfix | increment_prefix | decrement_prefix ), terminator ;

- callstatement    := [ stringliteral, comma ], trialexpression, terminator ;

- matchstatement   := matchexpression, [ terminator ] ;

- retnstatement    := retn, [ assignment ], terminator ; (* one value only; the terminator can be left out before a closing brace *)

- panicstatement   := opanic, identifier, terminator ;

- ejectstatement   := oeject, identifier, terminator ;

- syncstatement    := sync, cursor, place, terminator ;

- releasestatement := release, cursor, place, terminator ;

- yieldstatement   := yield, terminator ;

- fdefnbody        := [ typeparameters ], parameters, returnsignature, scopeblock ;

- localfunctiondefnstatement := var, [ effectmarker ], identifier, fdefnbody, [ terminator ] ;

- basicforstatement := for, openbracket, ( simpledeclunit | expressionstatement | terminator ), [ assignment ], terminator, [ assignment ], closebracket, scopeblock ;

- abridgedforstatement := for, openbracket, identifier, in, ternary, [ range, ternary ], closebracket, scopeblock ; (* the end of a range is not part of it *)

- forstatement     := basicforstatement | abridgedforstatement ;

- dowhilestatement := do, scopeblock, while, openbracket, assignment, closebracket, [ terminator ] ;

- whilestatement   := while, openbracket, assignment, closebracket, scopeblock ;

- ifstatement      := if, openbracket, assignment, closebracket, scopeblock ;

- elseifstatement  := elif, openbracket, assignment, closebracket, scopeblock ;

- elsestatement    := else, scopeblock ;

- caseblock        := case, assignment, cursor, { case, assignment, cursor }, { blockstatement } ; (* has to end with break, continue, retn, panic_on or eject_on *)

- switchblock      := openbrace, { caseblock }, [ default, cursor, { blockstatement } ], closebrace ;

- switchstatement  := switch, openbracket, assignment, closebracket, switchblock ;

- breakstatement   := break, terminator ;

- continuestatement := continue, terminator ;

- pausestatement   := pause, openbracket, identifier, [ errtype ], closebracket, scopeblock, [ terminator ] ; (* only inside a `defer` block *)

- invariantstatement := [ link ], invariants, scopeblock, [ terminator ] ;

- deferstatement   := defer, ( link, invariants, scopeblock | [ link ], scopeblock ), [ terminator ] ;

- branchstatement  := ifstatement, { elseifstatement }, [ elsestatement ] | switchstatement ;

- controlstatement := branchstatement | forstatement | whilestatement | dowhilestatement ;

- flowstatement    := breakstatement | continuestatement ;

- blockstatement   := declstatement | destructuring | localfunctiondefnstatement | expressionstatement | callstatement | matchstatement | controlstatement | flowstatement | invariantstatement | deferstatement | pausestatement | retnstatement | panicstatement | ejectstatement | syncstatement | releasestatement | yieldstatement ;

- scopeblock       := openbrace, { blockstatement }, closebrace ;

(* ---- Source file ---- *)

- modulestatement  := module, cursor, string, terminator ;

- reqrstatement    := require, cursor, string, [ aliaser, identifier ], terminator ;

- exportitem       := multiply | usertype | identifier ;

- exportstatement  := export, openbrace, exportitem, { comma, exportitem }, closebrace, terminator ;

- effectmarker     := lt, modulo, "IO", gt ;

- globalliteraldefnstatement := def, cursor, identifier, [ typename ], ternary, terminator ; (* the value has to be known while compiling *)

- globalfunctiondefnstatement := def, cursor, [ effectmarker ], identifier, fdefnbody, terminator ;

- globaldefnstatement := globalliteraldefnstatement | globalfunctiondefnstatement ;

- impldefnstatement := visibility, cons, identifier, [ typename ], assignmentoperator, assignment, terminator ; (* only inside `init`; makes a field and gives it its first value *)

- implinit         := "init", parameters, returnsignature, openbrace, { blockstatement | impldefnstatement }, closebrace ;

- implentry        := "entry", openbracket, selfref, closebracket, scopeblock ;

- implfunction     := [ visibility ], cons, selfref, cursor, identifier, fdefnbody, [ terminator ] ;

- implinherits     := inherits, openbrace, ( multiply | identifier, { comma, identifier } ), closebrace, terminator ; (* what the abstract parents pass on; their names are not repeated *)

- implementation   := impl, [ abstract ], identifier, [ binder, identifier, { comma, identifier } ], openbrace, [ implinherits ], { implinit | implentry | implfunction }, closebrace, terminator ;

- topleveldefn     := globaldefnstatement | implementation | [ static ], const, declsolution, { comma, declsolution }, terminator | ( structure | enumeration | traitform ), [ terminator ] ;

- mainblock        := begin, cursor, parameters, returnsignature, { blockstatement }, end, [ terminator ] ;

- programblock     := [ modulestatement ], { reqrstatement }, { topleveldefn }, [ mainblock ], { topleveldefn }, [ exportstatement ], EOF ;
