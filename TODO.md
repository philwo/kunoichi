# Kunoichi TODO

E2E test status: **68 passed, 0 failed, 83 skipped** out of 151 tests.

## Already implemented

- Ninja file parsing (rules, build statements, variables, includes, subninja, pools, default)
- Variable expansion (`$var` and `${var}`)
- Build graph construction and parallel execution
- Incremental builds via `.ninja_log` (command hashes + output mtimes)
- Discovered dependency tracking via `.ninja_deps` (depfile + deps=gcc)
- Implicit default targets (build all root outputs when no targets/default specified)
- Rule description in build output (show description instead of command)
- Phony targets (including no-inputs case)
- Response files (`rspfile` / `rspfile_content`), preserved on failure
- Progress counter (`[x/y]` format)
- Error messages matching Ninja format (tabs, unknown rule, cycles, include cycles)
- `ninja_required_version` enforcement
- CLI flags: `-f`, `-v`, `-C`, `-j`, `-k`, `-n`, `-d keeprsp`, `-d keepdepfile`, `--quiet`, `--version`, `-h`

## Remaining work (by priority)

### 1. `-t` tools subsystem (30 tests)

Ninja's `-t` flag provides query and maintenance tools. This is a large but
self-contained subsystem with no dependency on other features.

**Tools to implement:**
- `list` — list available tools
- `commands` / `compdb` — print commands for targets (compilation database)
- `deps` — show stored dependencies
- `graph` — output GraphViz DOT of the build graph
- `query` — show inputs/outputs of a target
- `inputs` — list all inputs for targets
- `rules` — list all rules
- `targets` — list targets by depth/rule/all
- `clean` — remove built files (8 clean-related tests alone)
- `recompact` / `restat` / `cleandead` / `missingdeps` — log maintenance

**Suggested approach:** Start with `clean`, `compdb`, `query`, and `graph` as
they're most commonly used.

### 3. Dynamic dependencies / dyndep (7 tests)

The `dyndep` edge attribute allows runtime dependency discovery. A build edge
can declare `dyndep = <file>`, and Ninja parses that file to discover additional
inputs/outputs before executing dependent edges.

**What's needed:**
- Parse `dyndep` attribute on build edges
- Load and parse `.ninja_dyndeps` files (ninja_dyndep_version = 1)
- Update the build graph with discovered dependencies before execution

### 4. Validation edges (4 tests)

The `|@` syntax on build edges declares validation targets that are
automatically added to the top-level build when their parent edge is built.
Used for test/lint targets that should run alongside builds.

**What's needed:**
- Parse `|@` in build edge syntax (already parsed as `PIPE_AT`)
- When a build edge with validations is reachable from the targets, add its
  validation targets to the build as well

### 5. Restat (4 tests)

The `restat = 1` rule attribute tells Ninja to re-check output file mtimes
after execution. If an output didn't actually change, downstream targets are
skipped. Requires incremental builds first.

### 6. Small features

| Feature | Tests | Effort | Notes |
|---------|-------|--------|-------|
| `-w phonycycle=warn\|err` | 2 | Small | Detect `build a: phony a` self-references |
| NINJA_STATUS format codes | 1 | Medium | `%s`, `%t`, `%f`, `%r`, `%e`, `%p` in env var |
| Caret syntax (`target^`) | 1 | Small | Resolve to first output of edge consuming target |
| Manifest regeneration | 1 | Medium | Reload build.ninja when it's a build output with `generator` |
| Generator flag | 1 | Small | Don't rebuild when generator command changes (needs incremental) |
| Spellcheck suggestions | 1 | Medium | Suggest closest target name on typo |
| Console pool enforcement | 0 | Small | Limit console pool to depth=1 (parsed but not enforced) |
