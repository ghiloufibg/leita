# Leita

A lightweight, high-performance full-text search engine for the JVM, in the spirit of Elasticsearch: index JSON documents over a REST API, search them with relevance ranking, filter, sort and aggregate — with the search engine core written entirely by hand.

## Goal

Understand how search engines really work by building the core yourself: text analysis, the inverted index, compressed postings, immutable segments, relevance scoring, query execution and near-real-time indexing. These are the ideas behind Lucene, and therefore behind Elasticsearch, OpenSearch and Solr.

The rule that defines the project: **the engine is hand-written; the plumbing is not.** HTTP, JSON, logging and testing use mature open-source libraries, because rewriting them teaches nothing about search.

## Non-goals

- Not built on Lucene. Lucene *is* the core this project exists to build. It is allowed only in test scope, as an oracle and a performance reference.
- Not Elasticsearch-compatible. The REST API and query language are shaped like Elasticsearch's so they feel familiar, but existing Elasticsearch clients and tools are not a target.
- Not distributed. One node, one process. No cluster, no replication, no cross-node shards in v1.
- Not a vector database. Full-text search first; vector search is a possible stretch goal.

## Host language

**Java 25** (LTS).

- **FFM API (`MemorySegment`, `Arena`)**: memory-mapped segment files, read without copying and without putting index data on the Java heap. This is how Lucene reads its index too.
- **Sealed interfaces + records**: the query tree (`TermQuery`, `BoolQuery`, `PhraseQuery`, `RangeQuery`…), field types and analysis tokens.
- **Pattern matching for switch**: query planning and rewriting.
- **Virtual threads** for request handling, which is I/O-bound. **A fixed pool of platform threads**, sized to the CPU count, for searching segments in parallel, which is CPU-bound. Knowing which work belongs on which kind of thread is one of the design lessons.
- **Vector API** (incubating): stretch goal for faster postings decoding.

## Dependency policy

The codebase is split into a pure core and adapters, in the hexagonal style:

| Area | Rule | Allowed libraries |
|---|---|---|
| Engine core (analysis, index, codec, scoring, query, segments) | **Hand-written, zero dependencies** | JDK only |
| REST API and HTTP server | Library | Javalin (on Jetty, with virtual threads) |
| JSON | Library | Jackson |
| CLI | Library | picocli |
| Logging | Library | SLF4J + Logback |
| Tests and benchmarks | Library | JUnit 5, AssertJ, JMH; Lucene as test oracle |

This is enforced: `maven-enforcer-plugin` bans any non-JDK dependency in the core modules, and bans Lucene, Elasticsearch and OpenSearch everywhere outside test scope. The core never imports anything from the adapters.

## Core concepts (hand-written)

- **Analysis**: turning text into terms. A tokenizer (Unicode-aware word boundaries via `java.text.BreakIterator`), lowercasing, ASCII folding (`é` → `e`), stop words, and an English stemmer (Porter, written by hand). French as a second language is a natural stretch goal.
- **Inverted index**: for every term, the list of documents containing it (postings), with term frequencies and positions for phrase queries.
- **Postings compression**: document IDs stored as gaps (delta encoding), packed in blocks of 128 with frame-of-reference bit packing, plus skip data so a search can jump over blocks without decoding them. This is where most of the performance comes from.
- **Term dictionary**: sorted terms with prefix compression and a small in-memory index for fast lookup. A finite state transducer (what Lucene uses) is a stretch goal.
- **Immutable segments**: the index is a set of write-once segments. New documents go to a new segment; deletes are recorded in a "live docs" bitset; an update is a delete plus an add. Immutability is what makes concurrent search simple and safe.
- **Merging**: a background tiered merge policy combines small segments into larger ones and drops deleted documents.
- **Near-real-time search**: documents are buffered in memory and become searchable when the buffer is flushed to a segment (a refresh, every second by default). A write-ahead log (translog) makes acknowledged writes durable before they reach a segment, and is replayed after a crash.
- **Doc values**: column-oriented per-field storage for sorting, filtering by range and aggregations. Search needs "term → documents"; sorting and aggregations need "document → value". The engine keeps both.
- **Scoring**: BM25, the standard relevance formula, with per-field length normalization.
- **Query execution**: document-at-a-time evaluation. Conjunctions (AND) advance all iterators with skipping; disjunctions (OR) merge them with a heap; the top results are kept in a bounded min-heap. Block-Max WAND, which skips documents that cannot reach the top-k, is a stretch goal.

## Features

- **Index management**: create, delete, list indexes, with mappings (`text`, `keyword`, `long`, `double`, `date`, `boolean`) and dynamic mapping when a new field appears.
- **Documents**: index, get by ID, update, delete, and a `_bulk` endpoint for fast loading.
- **Query language** (an Elasticsearch-shaped JSON subset): `match`, `match_phrase`, `term`, `terms`, `range`, `prefix`, `fuzzy`, `exists`, and `bool` with `must` / `should` / `filter` / `must_not`. Filters do not affect scores.
- **Results**: pagination, sorting by score or by field, highlighting of matched terms.
- **Aggregations**: `terms`, `range`, `histogram`, and `stats` (min, max, avg, sum, count), computed from doc values.
- **Operations**: refresh, flush, force merge, and index statistics (segment count, size, deleted documents).

## Architecture

- `leita-core`: shared domain types, exceptions, configuration.
- `leita-analysis`: tokenizers, filters, stemmers, analyzer registry.
- `leita-codec`: on-disk formats: postings, term dictionary, doc values, stored fields, live docs. Pure encoders and decoders over `MemorySegment`.
- `leita-index`: index writer, in-memory buffer, segments, refresh, merge policy, translog, crash recovery.
- `leita-search`: query tree, query parsing from the domain model, scoring, query execution, top-k collection, aggregations.
- `leita-engine`: the façade the adapters use: index management, document operations, search. The only entry point into the core.
- `leita-rest`: Javalin routes, Jackson mapping between JSON and the domain model, error responses.
- `leita-cli`: start the server, inspect an index on disk.
- `leita-bench`: JMH benchmarks and the corpus loader.

Dependency direction: `rest`/`cli` → `engine` → `search`/`index` → `codec`/`analysis` → `core`. Nothing in the core depends on Javalin, Jackson or picocli.

## Phases

### Phase 1: Analysis and an in-memory index (weeks 1–2)
- Tokenizer, filters and the Porter stemmer, tested against the official Porter test vocabulary.
- A simple in-memory inverted index with BM25 scoring and term, bool and phrase queries.
- A brute-force reference scorer that computes results by scanning every document. This becomes the permanent correctness oracle.

### Phase 2: On-disk segments (weeks 3–5)
- Postings codec with delta encoding, block bit packing and skip data.
- Term dictionary, stored fields and doc values formats.
- Memory-mapped segment reading through FFM.
- Codec round-trip tests: everything written must read back identically.

### Phase 3: Indexing lifecycle (weeks 6–7)
- Index writer, refresh, deletes and updates through live docs.
- Translog and crash recovery: kill the process during indexing, restart, and no acknowledged document may be lost.
- Tiered merge policy running in the background.

### Phase 4: Search features (weeks 8–9)
- Full query language, filters, sorting, pagination, highlighting.
- Aggregations over doc values.
- Parallel search across segments with a CPU-sized thread pool.

### Phase 5: REST API and performance (weeks 10–11)
- REST endpoints with Javalin and Jackson, including `_bulk`.
- JMH benchmarks on a real corpus (for example Wikipedia abstracts), measuring indexing throughput, query latency and index size.
- Lucene on the same corpus, with the same analysis, as a reference point. The goal is to understand the gap, not to beat Lucene.

### Phase 6: Stretch goals
- Block-Max WAND for faster top-k queries.
- Finite state transducer for the term dictionary.
- Vector API for postings decoding.
- French analyzer.
- Several shards inside one node, searched in parallel.
- Vector search (HNSW) next to full-text, for hybrid search.

## Testing

- **Brute-force differential tests**: for any query, the index-based engine must return exactly the same documents, in the same order, with the same scores as the brute-force scorer that scans raw documents. This is the main correctness check and runs on randomly generated documents and queries.
- **Lucene oracle**: on a real corpus, the set of matching documents for each query must equal Lucene's when both use the same analysis. Scores are compared with a tolerance, since Lucene stores length norms in a lossy one-byte form.
- **Crash tests**: kill the process at random points during indexing and merging; after restart, every acknowledged document must be searchable and nothing must be corrupted.
- **Codec tests**: round-trips, edge cases (empty postings, a single document, a term in every document, very long terms), and corrupted files detected by checksums.
- **REST tests**: end-to-end over HTTP, including error responses for malformed queries and unknown indexes.

## Working with Claude Code

Most of the code will be generated, so the learning comes from deciding, reading and verifying:

- **Write the oracles yourself**: the brute-force scorer and the differential test harness. Once they exist, every generated piece of the engine is checked automatically.
- **Write one core piece by hand**: the postings codec (delta encoding, bit packing, skipping) or BM25 scoring. Each is small enough to write in a few evenings and is central to how search works.
- **One component per session**, read fully before committing, with a short decision record for every on-disk format and every algorithm choice.
- **Explain it back**: before moving on from a phase, be able to explain on paper how a query flows from JSON to top-10 results.

## Tooling & conventions

- **Build tool**: Maven.
- **Code formatting**: Google Java Format, enforced (e.g. `fmt-maven-plugin`), run in CI and as a pre-commit hook.
- **Git hooks**:
  - `commit-msg` hook rejecting any commit message that mentions an AI assistant (Claude, Copilot, ChatGPT, etc.).
  - Commit messages follow Conventional Commits style: prefix (`feat`, `fix`, `chore`, `refactor`, `docs`, `test`, ...), short subject, max 3 lines total.
  - `pre-commit` hook running `mvn verify` (build + tests) and blocking the commit on failure.
- **Code style**: clean, self-documenting code (clear names, small methods) preferred over Javadoc/comments. Add a comment only where logic is genuinely complex or non-obvious (e.g. bit-packing layout, skip-list math, BM25 normalization, merge policy thresholds). Applies to test code as well as production code.
- **Naming convention**: standard Java `camelCase` for all regular methods. Only test methods annotated `@Test` use `snake_case`, for readable test names. Enforced via a Checkstyle `MethodName` rule scoped to `@Test`-annotated methods, not Google Java Format.
- **Test coverage**: tests must cover both normal/happy paths and exception/error paths (e.g. malformed query JSON, unknown field, mapping conflict, corrupted segment file, truncated translog, search during a merge, document larger than the limit), not just the success case.
- **Error types**: Leita-specific failures use dedicated unchecked exception types in `leita-core` (e.g. `LeitaMappingException`, `LeitaQueryException`, `LeitaIndexException`, `LeitaCorruptionException`, `LeitaNotFoundException`), all extending `RuntimeException`. No checked exceptions anywhere in the project. The REST layer maps them to clear JSON error responses with the right HTTP status.
- **Immutability**: immutable data structures (records, `List.of`/unmodifiable collections) preferred over mutable ones wherever feasible. Segments are immutable once written, which is the foundation of safe concurrent search. Deliberate exceptions: the in-memory indexing buffer and live-docs bitsets, each owned by a single component.
- **References**: use `final` for variables, fields, and parameters wherever possible.
- **Dependencies**: as described in the dependency policy. No Lombok. Use plain Java (records, standard getters/constructors).
- **Logging**: SLF4J API with Logback as the binding, configured once in `leita-core` and inherited by all modules. No logging inside the per-document scoring loop.
- **Project structure**: multi-module Maven project, as listed in Architecture.
- **Repo hygiene**: commit only essential source code and config files. No generated reports or ad-hoc markdown files, except `CLAUDE.md` and `README.md`. A `claudedocs/` folder is gitignored.

## Naming

Norse/Viking naming line, consistent with the other projects. *Leita* is Old Norse for "to search, to seek". The word lives on in modern Icelandic and Norwegian with the same meaning.
