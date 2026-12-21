# Leita

A full-text search engine for the JVM, written from scratch to understand how Lucene, Elasticsearch and
OpenSearch work. *Leita* is Old Norse for "to search, to seek".

The engine core (analysis, inverted index, codecs, scoring, query execution, segments, merging, translog)
uses the JDK only. Plumbing uses libraries: Javalin and Jackson for HTTP and JSON, picocli for the CLI,
SLF4J and Logback for logging. Lucene appears in test scope only, as a correctness and performance
reference. The REST API is shaped like Elasticsearch's, but it is not compatible with it.

Java 25, Maven.

## Build and run

```
mvn verify                       # build, format check, Checkstyle, all tests (about 3 minutes)
java -jar leita-cli/target/leita.jar serve --data-dir data --port 9200
java -jar leita-cli/target/leita.jar inspect data/books
```

```
curl -X PUT localhost:9200/books -H 'Content-Type: application/json' -d '{
  "mappings": {"properties": {
    "title":  {"type": "text", "analyzer": "english"},
    "author": {"type": "keyword"},
    "year":   {"type": "long"}}}}'

curl -X POST 'localhost:9200/books/_bulk?refresh=true' --data-binary $'
{"index": {"_id": "1"}}
{"title": "The Dispossessed", "author": "Le Guin", "year": 1974}
{"index": {"_id": "2"}}
{"title": "Dune", "author": "Herbert", "year": 1965}
'

curl -X POST localhost:9200/books/_search -H 'Content-Type: application/json' -d '{
  "query": {"bool": {"must": [{"match": {"title": "dispossessed"}}],
                     "filter": [{"range": {"year": {"gte": 1960}}}]}},
  "sort": [{"year": "desc"}],
  "aggs": {"authors": {"terms": {"field": "author"}}},
  "highlight": {"fields": {"title": {}}}}'
```

### API

| Method and path | Purpose |
|---|---|
| `PUT /{index}` | create an index; body: `mappings.properties`, `settings` |
| `GET /{index}`, `DELETE /{index}`, `GET /_cat/indices` | describe, delete, list |
| `PUT/POST /{index}/_doc/{id}`, `POST /{index}/_doc` | index a document (id generated when omitted) |
| `GET/DELETE /{index}/_doc/{id}` | real-time get (visible before refresh), delete |
| `POST /{index}/_update/{id}` | merge a partial `doc` into the stored document |
| `POST /{index}/_bulk`, `POST /_bulk` | NDJSON actions: `index`, `update`, `delete`; errors are per item |
| `GET/POST /{index}/_search` | search |
| `POST /{index}/_refresh`, `_flush`, `_forcemerge?max_num_segments=n` | operations |
| `GET /{index}/_stats` | documents, deleted documents, segments, size |

Queries: `match_all`, `match` (operator `or`/`and`), `match_phrase`, `term`, `terms`, `range`, `prefix`,
`fuzzy`, `exists`, `constant_score` and `bool` (`must`, `should`, `filter`, `must_not`,
`minimum_should_match`). Search options: `from`, `size`, `sort`, `highlight`, `_source`. Aggregations:
`terms`, `range`, `histogram`, `stats` (no sub-aggregations). Field types: `text`, `keyword`, `long`,
`double`, `date`, `boolean`; unknown fields are mapped dynamically, and a string also gets a
`<field>.keyword` subfield for sorting and aggregations.

Errors are JSON, `{"error": {"type", "reason"}, "status"}`: 404 for a missing index or document, 400 for a
malformed query, a mapping conflict, an oversized document or invalid JSON, 500 for corruption.

## Architecture

```
rest / cli  →  engine  →  search / index  →  codec / analysis  →  core
```

| Module | Contents |
|---|---|
| `leita-core` | field types, mapping, value coercion, exceptions, settings |
| `leita-analysis` | tokenizer (`BreakIterator`), lowercase, ASCII folding, stop words, Porter stemmer |
| `leita-codec` | file formats as pure encoders and decoders over `MemorySegment`: postings, term dictionary, norms, doc values, stored fields, live docs, checksums |
| `leita-index` | memory buffer, segment writer and merger, mmap reader, translog, commit points, tiered merge policy, `IndexWriter` |
| `leita-search` | sealed query tree, JSON query parser, planner, scorers, collectors, aggregations, highlighter |
| `leita-engine` | `LeitaEngine` and `LeitaIndex`, the only entry point for the adapters |
| `leita-rest`, `leita-cli` | Javalin routes and Jackson mapping; `serve` and `inspect` commands |
| `leita-bench` | corpus loaders, workload, JMH benchmarks, Lucene comparison |

`maven-enforcer-plugin` fails the build if a core module depends on anything but the JDK, SLF4J's API and
other Leita modules, or if Lucene, Elasticsearch or OpenSearch is used outside test scope.

### How a query becomes ten results

1. The REST layer decodes the JSON body into maps; `SearchRequestParser` and `QueryDsl` turn them into
   an immutable `Query` tree (sealed records) and reject anything malformed with `LeitaQueryException`.
2. `IndexWriter.acquireSnapshot()` returns an immutable list of segments with a snapshot of their
   deletions. It holds a reference on each segment, so a merge can retire them meanwhile.
3. `QueryPlanner` pattern-matches the tree into a `Weight`, computing document counts, average field
   length and document frequencies over live documents of all segments.
4. Each segment, in parallel on a pool of platform threads sized to the CPU count, builds a `Scorer` and
   iterates it document by document. Conjunctions advance every iterator to the largest current
   document using the skip data; disjunctions merge iterators with a min-heap. A bounded heap keeps
   the best `from + size` hits and aggregation collectors read doc values.
5. Segment results are merged, ids and sources are fetched for the page only, highlights are computed,
   and Jackson serializes the response.

## Design decisions

**Analysis.** `BreakIterator` word boundaries; tokens carry a position and character offsets. Removed
stop words leave a position gap, so `"cat of the house"` still keeps `cat` and `house` three apart and a
phrase query must include the gap. The values of a multi-valued text field are separated by a position
gap of 100, so a phrase never spans two values. Analyzers: `standard` (lowercase, ASCII folding),
`english` (adds stop words and the Porter stemmer, checked against the full official Porter vocabulary
of 23,531 words), `keyword`.

**Segments are immutable.** A refresh turns the memory buffer into a segment; deletes only clear a bit in
a live-docs bitset; an update is delete plus add. Everything a searcher touches is therefore either
immutable or a snapshot copy, and searches take no lock.

**Segment files** (all big-endian, each with a header and a footer holding a CRC-32 of the whole file,
verified when the segment is opened; a flipped byte or truncation raises `LeitaCorruptionException`):

| File | Content |
|---|---|
| `.doc` | per term: skip table, then blocks of 128 doc-id gaps and frequencies bit-packed with frame of reference, then a tail of fewer than 128 as vints |
| `.pos` | per document, per term: positions as vint gaps |
| `.tim` | per field, terms sorted by code point in blocks of 16: the first term whole, the others prefix-compressed with offsets as differences, then a table of block offsets that readers binary search |
| `.nrm` | token count per document and text field, 4 bytes each |
| `.dvd` | doc values: numbers (dates, booleans and doubles are encoded as longs whose order is the value order) and keyword ordinals into the term dictionary, as an offsets table plus values |
| `.fdt` | stored `_source`, a compact binary encoding of the JSON, with an offsets table |
| `.si` | field table and where each field's data starts |
| `<segment>.<n>.liv` | live-docs bitset, written at flush when deletions changed |
| `segments_N` | commit point: segments, deletion generations, mapping, translog generation; published by an atomic rename |

*Why gaps and blocks.* Document ids ascend, so their gaps are small and bit-pack well; a term in every
document packs to zero bits per value. The skip table gives each block's last document and its byte
sizes, so a reader can jump over blocks without decoding them. It is a single level, so jumping is linear in
the number of blocks skipped, which is cheap next to decoding; a multi-level list would make it
logarithmic.

**Scoring.** BM25 as Lucene computes it, `idf * tf / (tf + k1 * (1 - b + b * length / avgLength))`, with
`k1` 1.2 and `b` 0.75 and `idf = ln(1 + (N - n + 0.5) / (n + 0.5))`. Statistics count live documents only,
so results do not depend on how documents happen to be spread over segments or on unmerged deletions.
Keyword fields have no norms, so their score is `idf * tf / (tf + k1)`. A phrase scores with the sum of
its terms' idf and its phrase frequency. `term` on numbers, `terms`, `prefix`, `fuzzy`, `range` and
`exists` score 1; `filter` and `must_not` clauses never score. A `bool` adds the scores of its matching
`must` clauses and then its `should` clauses, in clause order, which makes floating point results
reproducible. Ties are broken by document id.

**Durability.** Every write is validated, appended to the translog and only then applied. With the default
`request` durability the translog is fsynced before a write or a whole bulk is acknowledged. A flush
fsyncs the new segments, writes deletion files, rolls the translog to a new generation, publishes a new
commit by atomic rename and only then deletes the older translog files and unreferenced segment files.
Recovery opens the last commit, verifies its segments and replays the translog from the generation the
commit names. A torn record at the end of the newest translog file, the footprint of a crashed write, is
cut off; damage anywhere else is reported as corruption. Because replay is idempotent (an index is delete
plus add), a crash at any moment, including in the middle of a merge, leaves a recoverable directory.

**Merging.** `TieredMergePolicy` merges `mergeFactor` segments of similar size (segments under 1000
documents count as equal) and rewrites a segment alone once half of it is deleted. A merge is a k-way
merge of the sorted term dictionaries and a copy of postings, norms, doc values and stored fields through
a document-id remapping that drops deleted documents. It runs on a background thread without holding the
write lock; deletions that arrive while it runs are carried over to the merged segment.

**Threads.** Request handling waits on I/O and runs on virtual threads. Searching segments is CPU-bound
and runs on a fixed pool of platform threads sized to the CPU count. Writes to one index are serialized by
one lock; searches never take it.

**Source documents** are stored in a canonical form (every integer a long, every float a double) at
write time, so a real-time get returns the same types before and after a refresh.

## Testing

| What | Where |
|---|---|
| Brute-force oracle: random documents and queries, including bool, phrase, fuzzy, range, sort, paging and aggregations, must give the same documents in the same order with the same scores. Run against memory, mapped segments, deletions, merges and the full write path with restarts. | `leita-search` and `leita-engine` tests (`DifferentialHarness`) |
| Lucene oracle: matching documents equal Lucene's on a random corpus and on real novels from Project Gutenberg (downloaded once; skipped if offline); scores within 5 percent (15 percent on long paragraphs, where Lucene's length encoding is lossy). | `LuceneOracleTest` |
| Crash test: a child process indexes, updates, deletes, flushes and merges while it is killed at random moments eight times in a row; every acknowledged write must be present after recovery. | `CrashRecoveryTest` |
| Codec round trips, empty and huge terms, corruption and truncation detection | `leita-codec` tests |
| End-to-end HTTP, including error responses | `RestApiTest` |

The differential tests print how many of their random requests returned hits, sorted by a field or
carried aggregations, so a harness that compares two empty results cannot pass unnoticed.

## Benchmarks

```
mvn -q -pl leita-bench -am test-compile dependency:build-classpath \
    -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test
cd leita-bench && java -Xmx3g -Dleita.bench.docs=100000 \
    -cp "target/test-classes;target/classes;$(cat target/cp.txt)" dev.leita.bench.RunBenchmarks
```

The corpus is Project Gutenberg paragraphs scaled up by sampling their word frequencies; pass
`-Dleita.bench.corpus=file.tsv` (one `title<TAB>text` document per line) to use another one, for example
a Wikipedia abstracts dump. Lucene indexes the very same tokens that Leita's analyzer produces.

The runner writes a results table (indexing throughput, index size, merge time, and per-query latency
for ten query shapes, each against Lucene) to `target/benchmarks.md`. **No results are recorded here
yet**: the one full run attempted was stopped at 60 percent because the machine ran out of memory, so
there are no numbers to quote. Run it on a machine with 4 GB or more free and paste the table in.

## Limitations

One node, one process; no replication or sharding. No sub-aggregations, no `slop` on phrases, no
`create` bulk action (use `index`), no date math in ranges. Field values are limited to the six types
above. Documents are limited to `max_document_bytes` (10 MB by default). The memory buffer is flushed only on refresh,
so a very large bulk without refresh needs heap proportional to the batch.
