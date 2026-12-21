# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Current state

The repo contains only the design document `leita-PROJECT.md` (plus IDE files). There is no source code, `pom.xml`, or test suite yet, so there are no build/lint/test commands to run. Read `leita-PROJECT.md` before starting work; it is the source of truth for scope, architecture and conventions. Per the plan, the build tool is Maven (multi-module), so once modules exist expect `mvn verify` for build + tests and `mvn -pl <module> -Dtest=<Class>#<method> test` for a single test. Confirm against the real `pom.xml` once it exists.

## What Leita is

A hand-written full-text search engine for the JVM (Java 25), in the spirit of Elasticsearch/Lucene, with an Elasticsearch-shaped REST API. It is a single-node learning project. It is not built on Lucene, not Elasticsearch-compatible, and not distributed.

Defining rule: **the engine core is hand-written with zero dependencies (JDK only); the plumbing uses libraries.**

| Area | Allowed |
|---|---|
| Core (analysis, index, codec, scoring, query, segments) | JDK only |
| REST/HTTP | Javalin (Jetty, virtual threads) |
| JSON | Jackson |
| CLI | picocli |
| Logging | SLF4J + Logback |
| Tests/benchmarks | JUnit 5, AssertJ, JMH; Lucene only as a test-scope oracle |

`maven-enforcer-plugin` is planned to ban non-JDK dependencies in core modules, and Lucene/Elasticsearch/OpenSearch outside test scope. Do not add a dependency that violates this table. No Lombok.

## Planned architecture

Multi-module Maven. Dependency direction: `rest`/`cli` → `engine` → `search`/`index` → `codec`/`analysis` → `core`. The core never imports Javalin, Jackson or picocli.

- `leita-core`: domain types, exceptions, config (Logback configured here)
- `leita-analysis`: tokenizer (`BreakIterator`), lowercase, ASCII folding, stop words, hand-written Porter stemmer
- `leita-codec`: on-disk formats as pure encoders/decoders over `MemorySegment` (postings with delta + 128-block bit packing + skip data, term dictionary, doc values, stored fields, live docs)
- `leita-index`: writer, in-memory buffer, immutable segments, refresh, tiered merge, translog and crash recovery
- `leita-search`: sealed query tree, BM25 scoring, document-at-a-time execution, bounded top-k heap, aggregations
- `leita-engine`: the only entry point into the core for adapters
- `leita-rest`, `leita-cli`, `leita-bench` (JMH + corpus loader)

Key design ideas that span modules:
- Segments are write-once. Deletes go in a live-docs bitset and an update is delete plus add. This is what makes concurrent search safe.
- Documents are searchable after a refresh (default 1s). The translog makes acknowledged writes durable and is replayed after a crash.
- Both "term → docs" (postings) and "doc → value" (doc values, for sorting, range filters and aggregations) are kept.
- Threading: virtual threads for I/O-bound request handling, a fixed CPU-sized platform-thread pool for parallel per-segment search.
- Use sealed interfaces and records for the query tree, field types and tokens, and pattern-matching switch for planning and rewriting.

## Correctness oracles

- A brute-force reference scorer that scans raw documents is the permanent oracle. Differential tests on random documents and queries must match the index-based engine on docs, order and scores.
- Lucene is a test-scope oracle: matching doc sets must equal Lucene's with the same analysis, with a score tolerance because of Lucene's lossy length norms.
- Crash tests: no acknowledged document may be lost after a kill and restart.
- Codec round-trip tests, with checksums detecting corrupted files.
- Tests cover error paths as well as happy paths (malformed query JSON, unknown field, mapping conflict, corrupted segment, truncated translog, search during merge, oversized document).

## Conventions (from the project doc)

- Google Java Format, enforced (`fmt-maven-plugin`).
- Prefer self-documenting code over Javadoc/comments. Comment only non-obvious logic such as bit-packing layout, skip-list math, BM25 normalization and merge thresholds. This applies to tests too.
- `camelCase` methods, except `@Test` methods, which use `snake_case` (planned Checkstyle `MethodName` rule scoped to `@Test`).
- Use `final` for variables, fields and parameters wherever possible. Prefer immutable data (records, `List.of`). Exceptions: the in-memory indexing buffer and live-docs bitsets, each owned by one component.
- No checked exceptions. Use dedicated unchecked types in `leita-core` extending `RuntimeException`: `LeitaMappingException`, `LeitaQueryException`, `LeitaIndexException`, `LeitaCorruptionException`, `LeitaNotFoundException`. The REST layer maps them to JSON errors with proper HTTP status.
- No logging inside the per-document scoring loop.

## Git and repo hygiene

- Conventional Commits (`feat`, `fix`, `chore`, `refactor`, `docs`, `test`, ...), short subject, at most 3 lines total.
- A planned `commit-msg` hook rejects commit messages that mention an AI assistant (Claude, Copilot, ChatGPT, etc.). **Do not add `Co-Authored-By` or "Generated with Claude" lines to commits in this repo**, even though default tooling guidance says to. This project rule takes precedence.
- A planned `pre-commit` hook runs `mvn verify` and blocks on failure.
- Commit only essential source and config. No generated reports or ad-hoc markdown besides `CLAUDE.md` and `README.md`. `claudedocs/` is gitignored, so put Claude-authored analyses there.
