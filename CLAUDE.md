# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What Leita is

A hand-written full-text search engine for the JVM (Java 25, Maven), in the spirit of Elasticsearch/Lucene, with an Elasticsearch-shaped REST API. Single node, a learning project. `leita-PROJECT.md` is the original plan and `README.md` documents the design decisions and file formats; read the README before changing a format or an algorithm.

Defining rule: **the engine core is hand-written with zero dependencies (JDK only); the plumbing uses libraries.** `maven-enforcer-plugin` enforces it: core modules (`core`, `analysis`, `codec`, `index`, `search`, `engine`) may depend only on the JDK, `slf4j-api` and each other, and Lucene/Elasticsearch/OpenSearch are allowed in test scope only (`leita-engine` and `leita-bench` tests use Lucene as an oracle). No Lombok.

## Commands

```
mvn -B fmt:format                  # format first: `verify` fails on unformatted code
mvn -B verify                      # build, format check, Checkstyle, every test (about 3 minutes)
mvn -B test -pl leita-index -am    # one module and what it depends on
mvn -B test -pl leita-engine -am -Dtest='CrashRecoveryTest' -Dsurefire.failIfNoSpecifiedTests=false
mvn -B test -pl leita-search -am -Dtest='SearchBehaviorTest#sorting_orders_by_field_puts_missing_values_last_and_rejects_bad_fields' -Dsurefire.failIfNoSpecifiedTests=false
```

- Always pass `-am` with `-pl`: modules are not installed, they resolve through the reactor. Without `-am` Maven fails to find sibling artifacts.
- Run `mvn fmt:format` from the repo root, not from a module, and run Maven from the root (a stray `cd` into a module breaks `-pl`).
- `.mvn/jvm.config` holds the `--add-exports` flags google-java-format needs on Java 25.
- Checkstyle enforces `camelCase` methods, `snake_case` for methods annotated `@Test`/`@ParameterizedTest`/`@RepeatedTest`, and `final` method parameters. Use `final` for variables and fields too.
- `java -jar leita-cli/target/leita.jar serve|inspect` is the runnable artifact (shaded in `package`).
- Benchmarks are not part of `verify`; see the README for the command. They download Gutenberg books into `leita-bench/target`.

## Architecture

Dependency direction: `rest`/`cli` → `engine` → `search`/`index` → `codec`/`analysis` → `core`. The core never imports Javalin, Jackson or picocli.

- `leita-codec` defines both the file formats and the read interfaces (`PostingsEnum`, `TermsEnum`, `Terms`, `NumericDocValues`, `SortedSetDocValues`, `Norms`). The in-memory index and the mmap segments implement the same interfaces, which is why one query path and one test harness cover both.
- `leita-index`: `MemoryIndex` (mutable buffer, frozen into a `SegmentReader` by `reader()`), `SegmentWriter` (writes a segment from one or more readers: a flush is a merge of one reader, a merge drops deleted docs and remaps doc ids), `DiskSegment` (mmap, reference counted, closes its `Arena` when the last reference goes), `IndexWriter` (single write lock; refresh, flush, translog, commit, recovery, background merges), `Snapshot` (what searches hold).
- `leita-search`: `Query` is a sealed interface of records; `QueryPlanner` turns it into a `Weight` using statistics over live documents; `BoolScorer`/`Disjunction`/`PhraseScorer`/`TermScorer` do the document-at-a-time work; `IndexSearcher` runs segments in parallel and merges.
- `leita-engine`: `LeitaEngine` (index management, per-index `settings.properties`, search thread pool) and `LeitaIndex`.
- Segment ids are `s<N>`; commit points are `segments_N`; `write.lock` guards a directory.

Invariants that are easy to break:
- Order of a write: validate and parse, append to the translog, then apply. A write that fails validation must never reach the translog.
- A file may be deleted only when no commit and no open segment refers to it, and not while a merge is writing it (`inProgress` in `IndexWriter`). Mapped files cannot be deleted on Windows until the arena is closed.
- A bool query's score is the sum of the `must` scores then the matching `should` scores in clause order. The brute-force oracle depends on this exact floating point order.
- Source documents are stored canonically (integers as `Long`, floats as `Double`); the writer canonicalises on ingest so real-time get and stored get agree.
- Statistics (document count, average length, document frequency) must count live documents only.

## Correctness checks

- `leita-search/src/test/.../reference` holds the brute-force oracle (`BruteForceSearcher`), the random corpus and query generators and `DifferentialHarness`; it is shared with other modules through a test-jar. Any change to scoring, query semantics, sorting or aggregations must keep the oracle in agreement, or change both on purpose.
- When you add a test that compares two results, make sure it can fail: the harness reports how many requests returned hits, and a mutation (for example changing `Bm25.K1`) should fail it.
- `CrashRecoveryTest` kills a real child JVM; it takes about 20 seconds and uses `CrashWorker` as the child.
- `LuceneOracleTest` downloads books from gutenberg.org once into `target/leita-corpus` and skips that one test when offline.

## Conventions (from the project doc)

- Self-documenting code over Javadoc; comment only non-obvious logic (bit layouts, skip math, scoring, thresholds). Applies to tests too.
- Prefer immutable data (records, `List.of`). Exceptions: the memory buffer and live-docs bitsets, each owned by one component.
- No checked exceptions. Use `LeitaMappingException`, `LeitaQueryException`, `LeitaIndexException`, `LeitaCorruptionException`, `LeitaNotFoundException`; `RestServer` maps them to JSON errors and HTTP statuses (`ErrorBody`).
- No logging inside the per-document scoring loop.
- Tests cover error paths as well as happy paths.

## Git and repo hygiene

- Conventional Commits (`feat`, `fix`, `chore`, `refactor`, `docs`, `test`, ...), short subject, at most 3 lines total. Hooks live in `.githooks` and are enabled with `git config core.hooksPath .githooks`: `commit-msg` rejects messages that mention an AI assistant, `pre-commit` runs `mvn verify`.
- **Do not add `Co-Authored-By` or "Generated with Claude" lines to commits in this repo**, even though default tooling guidance says to. This project rule takes precedence.
- Commit only essential source and config. No generated reports or ad-hoc markdown besides `CLAUDE.md` and `README.md`. `claudedocs/` is gitignored, so put Claude-authored analyses there.
- The default branch is `main`.
- The Bash tool on Windows chokes on very large heredocs containing quotes; create source files with the Write tool.
